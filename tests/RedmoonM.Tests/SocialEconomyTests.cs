using Microsoft.EntityFrameworkCore;
using RedmoonM.Persistence;
using RedmoonM.Persistence.Entities;
using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using RedmoonM.Server;
using RedmoonM.Server.Combat;
using RedmoonM.Server.Economy;
using RedmoonM.Server.Social;
using Xunit;

namespace RedmoonM.Tests;

public class PartyTests
{
    private static async Task<(GameSession A, GameSession B)> PairAsync(GameCore core, string prefix)
    {
        var a = await Flow.JoinAsync(core, new FakeTransport(), $"{prefix}a", $"{prefix}가");
        var b = await Flow.JoinAsync(core, new FakeTransport(), $"{prefix}b", $"{prefix}나");
        // Same channel and next to each other so experience sharing applies.
        b.Entity!.X = a.Entity!.X + 1;
        b.Entity.Y = a.Entity.Y;
        return (a, b);
    }

    [Fact]
    public async Task Party_CreateInviteAcceptAndLeave()
    {
        using var fixture = new GameFixture();
        var (a, b) = await PairAsync(fixture.Core, "pty");

        var created = fixture.Core.PartyCreate(a);
        Assert.True(created!.Success);
        Assert.Single(a.Party!.Members);

        var invited = fixture.Core.PartyInvite(a, new PartyInviteRequest(b.Player!.Name));
        Assert.True(invited!.Success, invited.Message);
        Assert.NotNull(b.PendingPartyInvite);

        var joined = fixture.Core.PartyRespond(b, new PartyRespondRequest(true));
        Assert.True(joined!.Success, joined.Message);
        Assert.Equal(2, a.Party!.Members.Count);
        Assert.Same(a.Party, b.Party);

        var left = fixture.Core.PartyLeave(b);
        Assert.True(left!.Success);
        Assert.Null(b.Party);
        Assert.Single(a.Party!.Members);
    }

    [Fact]
    public async Task Party_InviteWithoutParty_IsRejected()
    {
        using var fixture = new GameFixture();
        var session = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "ptysolo", "혼자");

        var result = fixture.Core.PartyInvite(session, new PartyInviteRequest("아무개"));
        Assert.False(result!.Success);
        Assert.Equal(ErrorCode.PartyNotFound, result.Code);
    }

    [Fact]
    public async Task Party_InviteUnknownTarget_IsRejected()
    {
        using var fixture = new GameFixture();
        var (a, _) = await PairAsync(fixture.Core, "ptymiss");
        fixture.Core.PartyCreate(a);

        var result = fixture.Core.PartyInvite(a, new PartyInviteRequest("없는사람"));
        Assert.False(result!.Success);
        Assert.Equal(ErrorCode.TargetNotFound, result.Code);
    }

    [Fact]
    public async Task Party_ExperienceIsSharedWithNearbyMembers()
    {
        using var fixture = new GameFixture();
        var (a, b) = await PairAsync(fixture.Core, "ptyexp");
        fixture.Core.PartyCreate(a);
        fixture.Core.PartyInvite(a, new PartyInviteRequest(b.Player!.Name));
        fixture.Core.PartyRespond(b, new PartyRespondRequest(true));

        var monster = Flow.NearestMonster(fixture.Core, a.Entity!);
        monster.X = a.Entity!.X + 1;
        monster.Y = a.Entity.Y;
        monster.Hp = 1;

        await fixture.Core.AttackAsync(a, new AttackRequest(monster.Id, 1));

        Assert.True(a.Player!.Exp > 0);
        Assert.True(b.Player!.Exp > 0, "the nearby party member must share the kill experience");
    }

    [Fact]
    public async Task Party_DistantMember_GetsNoExperience()
    {
        using var fixture = new GameFixture();
        var (a, b) = await PairAsync(fixture.Core, "ptyfar");
        fixture.Core.PartyCreate(a);
        fixture.Core.PartyInvite(a, new PartyInviteRequest(b.Player!.Name));
        fixture.Core.PartyRespond(b, new PartyRespondRequest(true));
        fixture.Core.PartySettings(a, new PartySettingsRequest(LootRules.Sequential, 3));
        b.Entity!.X = a.Entity!.X + 40;

        var monster = Flow.NearestMonster(fixture.Core, a.Entity!);
        monster.X = a.Entity.X + 1;
        monster.Y = a.Entity.Y;
        monster.Hp = 1;
        await fixture.Core.AttackAsync(a, new AttackRequest(monster.Id, 1));

        Assert.Equal(0, b.Player!.Exp);
    }

    [Fact]
    public async Task Party_OnlyLeaderCanChangeLootRule()
    {
        using var fixture = new GameFixture();
        var (a, b) = await PairAsync(fixture.Core, "ptyloot");
        fixture.Core.PartyCreate(a);
        fixture.Core.PartyInvite(a, new PartyInviteRequest(b.Player!.Name));
        fixture.Core.PartyRespond(b, new PartyRespondRequest(true));

        var memberTry = fixture.Core.PartySettings(b, new PartySettingsRequest(LootRules.Free, 10));
        Assert.False(memberTry!.Success);
        Assert.Equal(ErrorCode.NotPartyLeader, memberTry.Code);

        var leaderTry = fixture.Core.PartySettings(a, new PartySettingsRequest(LootRules.Free, 10));
        Assert.True(leaderTry!.Success);
        Assert.Equal(LootRules.Free, a.Party!.LootRule);
    }

    [Fact]
    public async Task Party_LeaderCanKickAMember()
    {
        using var fixture = new GameFixture();
        var (a, b) = await PairAsync(fixture.Core, "ptykick");
        fixture.Core.PartyCreate(a);
        fixture.Core.PartyInvite(a, new PartyInviteRequest(b.Player!.Name));
        fixture.Core.PartyRespond(b, new PartyRespondRequest(true));

        var kicked = fixture.Core.PartyKick(a, new PartyKickRequest(b.Player!.Name));

        Assert.True(kicked!.Success);
        Assert.Null(b.Party);
        Assert.Single(a.Party!.Members);
    }
}

public class GuildTests
{
    [Fact]
    public async Task Guild_CreateInviteAcceptAndInfo()
    {
        using var fixture = new GameFixture(configure: o => o.StartingGold = 50000);
        var leader = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "guilda", "길드장");
        var member = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "guildb", "길드원");

        var created = await fixture.Core.GuildCreateAsync(leader, new GuildCreateRequest("달빛길드"));
        Assert.True(created!.Success, created.Message);
        Assert.Equal(GuildRanks.Master, leader.GuildRank);
        Assert.True(leader.Player!.Gold < 50000);

        var invited = await fixture.Core.GuildInviteAsync(leader, new GuildInviteRequest(member.Player!.Name));
        Assert.True(invited!.Success, invited.Message);

        var joined = await fixture.Core.GuildRespondAsync(member, new GuildRespondRequest(true));
        Assert.True(joined!.Success, joined.Message);
        Assert.Equal(GuildRanks.Member, member.GuildRank);

        var info = await fixture.Core.GuildInfoAsync(leader);
        Assert.Equal(2, info!.Members.Count);
        Assert.Equal("길드장", info.MasterName);
    }

    [Fact]
    public async Task Guild_DuplicateName_IsRejected()
    {
        using var fixture = new GameFixture(configure: o => o.StartingGold = 50000);
        var first = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "guildc", "첫길드");
        var second = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "guildd", "둘길드");

        await fixture.Core.GuildCreateAsync(first, new GuildCreateRequest("같은이름"));
        var result = await fixture.Core.GuildCreateAsync(second, new GuildCreateRequest("같은이름"));

        Assert.False(result!.Success);
        Assert.Equal(ErrorCode.DuplicateGuildName, result.Code);
    }

    [Fact]
    public async Task Guild_CreationNeedsGold()
    {
        using var fixture = new GameFixture();
        var session = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "guilde", "무일푼");

        var result = await fixture.Core.GuildCreateAsync(session, new GuildCreateRequest("빈털길드"));
        Assert.False(result!.Success);
        Assert.Equal(ErrorCode.NotEnoughGold, result.Code);
    }

    [Fact]
    public async Task Guild_VaultDepositAndWithdrawRespectRanks()
    {
        using var fixture = new GameFixture(configure: o => o.StartingGold = 50000);
        var leader = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "guildf", "금고장");
        var member = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "guildg", "금고원");
        await fixture.Core.GuildCreateAsync(leader, new GuildCreateRequest("금고길드"));
        await fixture.Core.GuildInviteAsync(leader, new GuildInviteRequest(member.Player!.Name));
        await fixture.Core.GuildRespondAsync(member, new GuildRespondRequest(true));

        var deposit = await fixture.Core.GuildDepositAsync(leader, new GuildVaultRequest(5000, 0, 0));
        Assert.True(deposit!.Success, deposit.Message);

        var memberWithdraw = await fixture.Core.GuildWithdrawAsync(member, new GuildVaultRequest(1000, 0, 0));
        Assert.False(memberWithdraw!.Success);
        Assert.Equal(ErrorCode.GuildPermissionDenied, memberWithdraw.Code);

        var leaderWithdraw = await fixture.Core.GuildWithdrawAsync(leader, new GuildVaultRequest(1000, 0, 0));
        Assert.True(leaderWithdraw!.Success, leaderWithdraw.Message);
    }

    [Fact]
    public async Task Guild_MasterCanPromoteAnOfficer()
    {
        using var fixture = new GameFixture(configure: o => o.StartingGold = 50000);
        var leader = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "guildh", "승진장");
        var member = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "guildi", "승진원");
        await fixture.Core.GuildCreateAsync(leader, new GuildCreateRequest("승진길드"));
        await fixture.Core.GuildInviteAsync(leader, new GuildInviteRequest(member.Player!.Name));
        await fixture.Core.GuildRespondAsync(member, new GuildRespondRequest(true));

        var promoted = await fixture.Core.GuildSetRankAsync(leader, new GuildSetRankRequest(member.Player!.Name, GuildRanks.Officer));

        Assert.True(promoted!.Success, promoted.Message);
        Assert.Equal(GuildRanks.Officer, member.GuildRank);
    }

    [Fact]
    public async Task Guild_MasterCannotLeaveWithoutTransfer()
    {
        using var fixture = new GameFixture(configure: o => o.StartingGold = 50000);
        var leader = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "guildj", "탈퇴장");
        await fixture.Core.GuildCreateAsync(leader, new GuildCreateRequest("탈퇴길드"));

        var result = await fixture.Core.GuildLeaveAsync(leader);
        Assert.False(result!.Success);
        Assert.Equal(ErrorCode.NotGuildMaster, result.Code);
    }
}

public class ChatTests
{
    [Fact]
    public async Task Whisper_DeliversOnlyToTheTarget()
    {
        using var fixture = new GameFixture();
        var aTransport = new FakeTransport();
        var bTransport = new FakeTransport();
        var a = await Flow.JoinAsync(fixture.Core, aTransport, "chata", "귓말러");
        var b = await Flow.JoinAsync(fixture.Core, bTransport, "chatb", "수신자");
        aTransport.Clear();
        bTransport.Clear();

        var sent = fixture.Core.Chat(a, new ChatRequestEx("안녕", ChatScopes.Whisper, b.Player!.Name));

        Assert.True(sent);
        var received = bTransport.Last(Opcode.ChatDelivered);
        Assert.NotNull(received);
        Assert.Equal("안녕", ChatDelivered.Parse(received!.Value.Body).Text);
        Assert.NotNull(aTransport.Last(Opcode.ChatDelivered));
    }

    [Fact]
    public async Task Whisper_ToUnknownPlayer_ReturnsSystemNotice()
    {
        using var fixture = new GameFixture();
        var transport = new FakeTransport();
        var a = await Flow.JoinAsync(fixture.Core, transport, "chatc", "외톨이");
        transport.Clear();

        fixture.Core.Chat(a, new ChatRequestEx("안녕", ChatScopes.Whisper, "없는사람"));

        var reply = transport.Last(Opcode.ChatDelivered);
        Assert.NotNull(reply);
        Assert.Contains("찾을 수 없습니다", ChatDelivered.Parse(reply!.Value.Body).Text);
    }

    [Fact]
    public async Task Block_StopsIncomingWhispers()
    {
        using var fixture = new GameFixture();
        var a = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "chatd", "차단자");
        var bTransport = new FakeTransport();
        var b = await Flow.JoinAsync(fixture.Core, bTransport, "chate", "차단당함");
        await fixture.Core.BlockAddAsync(b, new BlockRequest(a.Player!.Name));
        bTransport.Clear();

        var sent = fixture.Core.Chat(a, new ChatRequestEx("안녕", ChatScopes.Whisper, b.Player!.Name));

        Assert.False(sent);
        Assert.Null(bTransport.Last(Opcode.ChatDelivered));
    }

    [Fact]
    public async Task PartyChat_ReachesEveryMember()
    {
        using var fixture = new GameFixture();
        var aTransport = new FakeTransport();
        var bTransport = new FakeTransport();
        var a = await Flow.JoinAsync(fixture.Core, aTransport, "chatf", "파티장");
        var b = await Flow.JoinAsync(fixture.Core, bTransport, "chatg", "파티원");
        fixture.Core.PartyCreate(a);
        fixture.Core.PartyInvite(a, new PartyInviteRequest(b.Player!.Name));
        fixture.Core.PartyRespond(b, new PartyRespondRequest(true));
        bTransport.Clear();

        var sent = fixture.Core.Chat(a, new ChatRequestEx("집합", ChatScopes.Party, string.Empty));

        Assert.True(sent);
        var broadcast = bTransport.Last(Opcode.ChatBroadcast);
        Assert.NotNull(broadcast);
        Assert.Equal(ChatScopes.Party, ChatBroadcast.Parse(broadcast!.Value.Body).Scope);
    }

    [Fact]
    public async Task Chat_WithoutParty_IsRejected()
    {
        using var fixture = new GameFixture();
        var session = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "chath", "무소속");

        var sent = fixture.Core.Chat(session, new ChatRequestEx("집합", ChatScopes.Party, string.Empty));
        Assert.False(sent);
    }

    [Fact]
    public async Task Chat_RepeatingTheSameLine_IsMuted()
    {
        using var fixture = new GameFixture();
        var session = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "chati", "도배꾼");

        fixture.Core.Chat(session, new ChatRequestEx("같은말", ChatScopes.Channel, string.Empty));
        fixture.Core.Chat(session, new ChatRequestEx("같은말", ChatScopes.Channel, string.Empty));
        fixture.Core.Chat(session, new ChatRequestEx("같은말", ChatScopes.Channel, string.Empty));

        Assert.True(session.ChatMutedUntilMs > ServerMetrics.NowMs());
        var blocked = fixture.Core.Chat(session, new ChatRequestEx("다른말", ChatScopes.Channel, string.Empty));
        Assert.False(blocked);
    }

    [Fact]
    public async Task GuildChat_RequiresGuildMembership()
    {
        using var fixture = new GameFixture(configure: o => o.StartingGold = 50000);
        var session = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "chatj", "길드없음");

        var sent = fixture.Core.Chat(session, new ChatRequestEx("길드인사", ChatScopes.Guild, string.Empty));
        Assert.False(sent);
    }
}

public class EconomyTests
{
    [Fact]
    public async Task Mail_SendClaimAndNoDoubleClaim()
    {
        using var fixture = new GameFixture();
        var sender = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "maila", "보낸이");
        var receiver = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "mailb", "받는이");

        var send = await fixture.Core.MailSendAsync(sender,
            new MailSendRequest(receiver.Player!.Name, "선물", "받아 주세요", "field_ration", 2, 0));
        Assert.True(send!.Success, send.Message);

        var box = await fixture.Core.MailListAsync(receiver);
        var mail = box!.Mails.Single(m => m.Subject == "선물");
        var claim = await fixture.Core.MailClaimAsync(receiver, new MailIdRequest(mail.MailId));
        Assert.True(claim!.Success, claim.Message);

        var again = await fixture.Core.MailClaimAsync(receiver, new MailIdRequest(mail.MailId));
        Assert.False(again!.Success);
        Assert.Equal(ErrorCode.MailAlreadyClaimed, again.Code);
    }

    [Fact]
    public async Task Mail_ExpiredCannotBeClaimed()
    {
        using var fixture = new GameFixture();
        var receiver = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "mailc", "만료수신");

        await using (var db = fixture.NewDbContext())
        {
            var item = db.Items.Single(i => i.Code == "field_ration");
            db.Mail.Add(new Mail
            {
                CharacterId = receiver.Player!.CharacterId,
                Subject = "만료 우편",
                ItemId = item.Id,
                ItemQuantity = 1,
                SentBy = "운영자",
                CreatedAtUtc = DateTime.UtcNow.AddDays(-40),
                ExpiresAtUtc = DateTime.UtcNow.AddDays(-10),
            });
            await db.SaveChangesAsync();
        }

        var box = await fixture.Core.MailListAsync(receiver);
        var mail = box!.Mails.Single();
        Assert.True(mail.IsExpired);

        var claim = await fixture.Core.MailClaimAsync(receiver, new MailIdRequest(mail.MailId));
        Assert.False(claim!.Success);
        Assert.Equal(ErrorCode.MailExpired, claim.Code);
    }

    [Fact]
    public async Task Trade_MovesItemsAndGoldOnlyAfterBothConfirm()
    {
        using var fixture = new GameFixture(configure: o => o.StartingGold = 1000);
        var a = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "tradea", "거래가");
        var b = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "tradeb", "거래나");
        var aBag = await fixture.Core.InventoryListAsync(a);
        var ration = aBag!.Items.Single(i => i.ItemCode == "field_ration");

        var request = await fixture.Core.TradeRequestAsync(a, new TradeRequestRequest(b.Player!.Name));
        Assert.True(request!.Success);
        var accepted = await fixture.Core.TradeRespondAsync(b, new TradeRespondRequest(true));
        Assert.True(accepted!.Success);

        await fixture.Core.TradeOfferAsync(a, new TradeOfferRequest(500, new[]
        {
            new TradeItem(ration.EntryId, "field_ration", "비상 식량", 2, 0),
        }));

        // One-sided confirmation must not move anything.
        var firstConfirm = await fixture.Core.TradeConfirmAsync(a, new TradeConfirmRequest(true));
        Assert.NotNull(firstConfirm);
        var aGoldAfterOneConfirm = a.Player!.Gold;
        Assert.Equal(1000, aGoldAfterOneConfirm);

        var done = await fixture.Core.TradeConfirmAsync(b, new TradeConfirmRequest(true));
        Assert.True(done!.Success, done.Message);

        Assert.Equal(500, a.Player.Gold);
        Assert.Equal(1500, b.Player.Gold);
        var bBag = await fixture.Core.InventoryListAsync(b);
        // The receiver started with 5 rations and received 2 more.
        Assert.Equal(7, bBag!.Items.Single(i => i.ItemCode == "field_ration").Quantity);
    }

    [Fact]
    public async Task Trade_CancelResetsTheWindow()
    {
        using var fixture = new GameFixture();
        var a = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "tradec", "취소가");
        var b = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "traded", "취소나");
        await fixture.Core.TradeRequestAsync(a, new TradeRequestRequest(b.Player!.Name));
        await fixture.Core.TradeRespondAsync(b, new TradeRespondRequest(true));

        fixture.Core.TradeCancel(a);

        Assert.Null(a.Trade);
        Assert.Null(b.Trade);
    }

    [Fact]
    public async Task Shop_BuyAndSellUpdateGoldAndInventory()
    {
        using var fixture = new GameFixture(configure: o => o.StartingGold = 5000);
        var session = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "shopa", "구매자");

        var buy = await fixture.Core.ShopBuyAsync(session, new ShopBuyRequest(1, "field_ration", 2));
        Assert.True(buy!.Success, buy.Message);
        Assert.Equal(5000 - 40 * 2, session.Player!.Gold);

        var bag = await fixture.Core.InventoryListAsync(session);
        var ration = bag!.Items.Single(i => i.ItemCode == "field_ration");
        var sell = await fixture.Core.ShopSellAsync(session, new ShopSellRequest(ration.EntryId, 1));

        Assert.True(sell!.Success, sell.Message);
        Assert.True(session.Player.Gold > 5000 - 40 * 2);
    }

    [Fact]
    public async Task Shop_BuyWithoutGold_IsRejected()
    {
        using var fixture = new GameFixture();
        var session = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "shopb", "무일푼2");

        var buy = await fixture.Core.ShopBuyAsync(session, new ShopBuyRequest(1, "field_ration", 1));
        Assert.False(buy!.Success);
        Assert.Equal(ErrorCode.NotEnoughGold, buy.Code);
    }

    [Fact]
    public async Task Npc_TalkReturnsDialogAndShop()
    {
        using var fixture = new GameFixture();
        var session = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "shopc", "손님");

        var dialog = fixture.Core.NpcTalk(session, new NpcTalkRequest(1));

        Assert.NotNull(dialog);
        Assert.Equal(1, dialog!.ShopId);
        Assert.NotEmpty(dialog.Options);
    }

    [Fact]
    public async Task Attendance_FirstClaimGivesGold_SecondIsRefused()
    {
        using var fixture = new GameFixture();
        var session = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "attena", "출석");

        var first = await fixture.Core.AttendanceClaimAsync(session);
        Assert.True(first!.Success, first.Message);
        Assert.True(first.Gold > 0);

        var second = await fixture.Core.AttendanceClaimAsync(session);
        Assert.False(second!.Success);
        Assert.Equal(ErrorCode.AttendanceAlreadyClaimed, second.Code);
    }

    [Fact]
    public async Task Ranking_ListsCharactersByLevel()
    {
        using var fixture = new GameFixture();
        var low = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "ranka", "낮은이");
        var high = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "rankb", "높은이");
        high.Player!.Level = 20;
        await fixture.Core.SaveCharacterPublicAsync(high);

        var ranking = await fixture.Core.RankingAsync(low, new RankingRequest(RankingKinds.Level));

        Assert.NotNull(ranking);
        Assert.Equal("높은이", ranking!.Entries.First().Name);
    }

    [Fact]
    public async Task Quest_AcceptProgressAndComplete()
    {
        using var fixture = new GameFixture();
        var session = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "questa", "의뢰");

        var accepted = await fixture.Core.QuestAcceptAsync(session, new QuestIdRequest(1));
        Assert.True(accepted!.Success, accepted.Message);

        // Five wolves (quest 1 target) advance the counter to complete.
        await using (var db = fixture.NewDbContext())
        {
            var row = db.QuestProgress.Single(q => q.CharacterId == session.Player!.CharacterId && q.QuestId == 1);
            row.Progress = 5;
            row.State = QuestStates.Complete;
            await db.SaveChangesAsync();
        }

        var goldBefore = session.Player!.Gold;
        var completed = await fixture.Core.QuestCompleteAsync(session, new QuestIdRequest(1));

        Assert.True(completed!.Success, completed.Message);
        Assert.True(session.Player.Gold > goldBefore);
    }

    [Fact]
    public async Task Quest_CompleteWithoutProgress_IsRejected()
    {
        using var fixture = new GameFixture();
        var session = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "questb", "미완료");
        await fixture.Core.QuestAcceptAsync(session, new QuestIdRequest(1));

        var result = await fixture.Core.QuestCompleteAsync(session, new QuestIdRequest(1));
        Assert.False(result!.Success);
        Assert.Equal(ErrorCode.QuestNotComplete, result.Code);
    }
}

public class PvpTests
{
    [Fact]
    public async Task Pk_OutsideSafeZone_DamagesAndPunishesTheKiller()
    {
        // PvP 는 명중 판정(min 5% 빗나감)이 있어 실제 난수면 5% 확률로 간헐 실패한다.
        // 판정을 고정해 결과만 검사한다(결함이 아니라 테스트 결정성).
        using var fixture = new GameFixture(random: new ScriptedRandom(new[] { 99 }, new[] { 0.5 }));
        var attacker = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "pka", "공격자");
        var victim = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "pkb", "피해자");

        // Move both far from the map centre (out of the safe zone) and next to each other.
        fixture.Core.World.Teleport(attacker.Entity!, 20, 20);
        fixture.Core.World.Teleport(victim.Entity!, 21, 20);
        victim.Player!.Exp = 1000;
        victim.Entity!.Hp = 1;

        var outcome = await fixture.Core.AttackAsync(attacker, new AttackRequest(victim.Entity.Id, 1));

        Assert.NotNull(outcome);
        Assert.True(outcome!.Value.Killed);
        Assert.True(victim.Dead);
        Assert.Equal(-fixture.Options.PkHonorPenalty, attacker.Player!.Honor);
        Assert.Equal(1, attacker.Player.PvpKills);
        Assert.True(victim.Player.Exp < 1000);
    }

    [Fact]
    public async Task Pk_InsideSafeZone_IsRefused()
    {
        using var fixture = new GameFixture();
        var attacker = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "pkc", "안전공격자");
        var victim = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "pkd", "안전피해자");
        victim.Entity!.X = attacker.Entity!.X + 1;
        victim.Entity.Y = attacker.Entity.Y;

        var outcome = await fixture.Core.AttackAsync(attacker, new AttackRequest(victim.Entity.Id, 1));

        Assert.Null(outcome);
        Assert.False(victim.Dead);
        Assert.Equal(0, attacker.Player!.Honor);
    }

    [Fact]
    public async Task Respawn_RestoresHealthAndClearsDeath()
    {
        using var fixture = new GameFixture();
        var session = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "pke", "부활");
        var monster = Flow.NearestMonster(fixture.Core, session.Entity!);

        fixture.Core.MarkPlayerDead(session, monster.Name, ServerMetrics.NowMs());
        Assert.True(session.Dead);

        var ok = await fixture.Core.RespawnAsync(session);

        Assert.True(ok);
        Assert.False(session.Dead);
        Assert.False(session.Entity!.IsDead);
        Assert.True(session.Entity.Hp > 0);
    }

    [Fact]
    public void DeathPenalty_IsThreePercentOfBankedExperience()
    {
        Assert.Equal(30, CombatSystem.DeathPenalty(1000));
        Assert.Equal(0, CombatSystem.DeathPenalty(10));
    }
}
