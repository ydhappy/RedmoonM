using Microsoft.EntityFrameworkCore;
using RedmoonM.Persistence;
using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using RedmoonM.Server;
using RedmoonM.Server.Catalogs;
using RedmoonM.Server.Gm;
using Xunit;

namespace RedmoonM.Tests;

public class GmCommandTests
{
    private static string? SeedDirectory()
    {
        var dir = new DirectoryInfo(AppContext.BaseDirectory);
        for (var i = 0; i < 8 && dir is not null; i++)
        {
            var candidate = Path.Combine(dir.FullName, "seed", "items.json");
            if (File.Exists(candidate))
            {
                return Path.Combine(dir.FullName, "seed");
            }

            dir = dir.Parent;
        }

        return null;
    }

    private static GmCommandRequest Cmd(string text) => new(text);

    [Fact]
    public async Task NormalPlayer_CannotRunCommands()
    {
        using var fixture = new GameFixture();
        var session = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "gmu01", "일반인");

        var outcome = await fixture.Core.ExecuteGmCommandAsync(session, Cmd("//who"));

        Assert.False(outcome.Ok);
        Assert.Equal(ErrorCode.GmOnly, outcome.Code);
    }

    [Fact]
    public async Task UnknownCommand_ReportsBadRequest()
    {
        using var fixture = new GameFixture();
        var gm = await Flow.JoinAsOperatorAsync(fixture.Core, new FakeTransport(), "gmg01", "운영1");

        var outcome = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//nonsense"));

        Assert.False(outcome.Ok);
        Assert.Equal(ErrorCode.BadRequest, outcome.Code);
        Assert.Contains("알 수 없는", outcome.Message);
    }

    [Fact]
    public async Task Help_ListsOnlyCommandsTheLevelMayUse()
    {
        using var fixture = new GameFixture();
        var gm = await Flow.JoinAsOperatorAsync(fixture.Core, new FakeTransport(), "gmg02", "운영2", AccessLevels.GM);

        var outcome = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//help"));

        Assert.True(outcome.Ok);
        Assert.Contains("//who", outcome.Message);
        Assert.DoesNotContain("//ban", outcome.Message); // ADMIN only
    }

    [Fact]
    public async Task Who_ListsOnlinePlayers()
    {
        using var fixture = new GameFixture();
        var gm = await Flow.JoinAsOperatorAsync(fixture.Core, new FakeTransport(), "gmg03", "운영3");
        await Flow.JoinAsync(fixture.Core, new FakeTransport(), "gmp03", "관찰대상");

        var outcome = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//who"));

        Assert.True(outcome.Ok);
        Assert.Contains("관찰대상", outcome.Message);
    }

    [Fact]
    public async Task Char_ShowsStatsForAnOnlineCharacter()
    {
        using var fixture = new GameFixture();
        var gm = await Flow.JoinAsOperatorAsync(fixture.Core, new FakeTransport(), "gmg04", "운영4");
        var target = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "gmp04", "부하");

        var outcome = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//char 부하"));

        Assert.True(outcome.Ok);
        Assert.Contains("Lv1", outcome.Message);
        Assert.Contains("골드", outcome.Message);
        Assert.NotNull(target.Player);
    }

    [Fact]
    public async Task Item_FindsCatalogEntryByCode()
    {
        using var fixture = new GameFixture();
        var gm = await Flow.JoinAsOperatorAsync(fixture.Core, new FakeTransport(), "gmg05", "운영5");

        var outcome = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//item wp_spear_01"));

        Assert.True(outcome.Ok);
        Assert.Contains("wp_spear_01", outcome.Message);
        Assert.Contains("공격", outcome.Message);
    }

    [Fact]
    public async Task Stat_ReportsServerHealth()
    {
        using var fixture = new GameFixture();
        var gm = await Flow.JoinAsOperatorAsync(fixture.Core, new FakeTransport(), "gmg06", "운영6");

        var outcome = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//stat"));

        Assert.True(outcome.Ok);
        Assert.Contains("TPS", outcome.Message);
        Assert.Contains("Online", outcome.Message);
    }

    [Fact]
    public async Task Give_WithoutReason_IsRejectedAndAudited()
    {
        using var fixture = new GameFixture();
        var gm = await Flow.JoinAsOperatorAsync(fixture.Core, new FakeTransport(), "gmg07", "운영7");

        var outcome = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//give 운영7 field_ration 1"));

        Assert.False(outcome.Ok);
        Assert.Equal(ErrorCode.BadRequest, outcome.Code);

        await using var db = fixture.NewDbContext();
        var row = db.AuditLogs.OrderByDescending(a => a.Id).First();
        Assert.Equal("denied", row.Result);
        Assert.Contains("사유", row.Detail);
    }

    [Fact]
    public async Task Give_AboveTheLimit_IsRejected()
    {
        using var fixture = new GameFixture();
        var gm = await Flow.JoinAsOperatorAsync(fixture.Core, new FakeTransport(), "gmg08", "운영8");

        var outcome = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//give 운영8 field_ration 5000 검증"));

        Assert.False(outcome.Ok);
        Assert.Contains("상한", outcome.Message);
    }

    [Fact]
    public async Task Give_ToOnlineCharacter_AddsItemAndWritesHashChainedAudit()
    {
        using var fixture = new GameFixture();
        var transport = new FakeTransport();
        var gm = await Flow.JoinAsOperatorAsync(fixture.Core, transport, "gmg09", "운영9");
        gm.GmLevel = AccessLevels.Admin;

        var outcome = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//give 운영9 ash_dust 5 검증 지급"));

        Assert.True(outcome.Ok, outcome.Message);
        await using var db = fixture.NewDbContext();
        Assert.True(db.Inventory.Any(i => i.CharacterId == gm.Player!.CharacterId
                                         && db.Items.Single(x => x.Id == i.ItemId).Code == "ash_dust"));

        var audit = db.AuditLogs.OrderByDescending(a => a.Id).First();
        Assert.Equal("gm_give", audit.Action);
        Assert.Equal("ok", audit.Result);
        Assert.Equal("ADMIN", audit.OperatorRole);
        Assert.True(AuditChain.Verify(db).Ok);
    }

    [Fact]
    public async Task Give_ToOfflineCharacter_DeliversByMail()
    {
        using var fixture = new GameFixture();
        var gm = await Flow.JoinAsOperatorAsync(fixture.Core, new FakeTransport(), "gmg10", "운영10");

        var offline = await Flow.LoginAsync(fixture.Core, new FakeTransport(), "gmp10");
        var characterId = await Flow.CreateCharacterAsync(fixture.Core, offline, "오프라인");

        var outcome = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//give 오프라인 moon_shard 3 오프라인 지급"));

        Assert.True(outcome.Ok, outcome.Message);
        await using var db = fixture.NewDbContext();
        var mail = db.Mail.Single(m => m.CharacterId == characterId);
        Assert.Contains("운영자 지급", mail.Subject);
        Assert.Equal(3, mail.ItemQuantity);
        Assert.NotNull(mail.ExpiresAtUtc);
    }

    [Fact]
    public async Task Gold_NegativeBeyondBalance_IsRejected()
    {
        using var fixture = new GameFixture();
        var gm = await Flow.JoinAsOperatorAsync(fixture.Core, new FakeTransport(), "gmg11", "운영11");

        var outcome = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//gold 운영11 -500 검증 차감"));

        Assert.False(outcome.Ok);
        Assert.Equal(ErrorCode.NotEnoughGold, outcome.Code);
    }

    [Fact]
    public async Task Gold_GrantsAndRecordsTheReason()
    {
        using var fixture = new GameFixture();
        var gm = await Flow.JoinAsOperatorAsync(fixture.Core, new FakeTransport(), "gmg12", "운영12");

        var outcome = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//gold 운영12 1500 이벤트 보상"));

        Assert.True(outcome.Ok, outcome.Message);
        Assert.Equal(1500, gm.Player!.Gold);

        await using var db = fixture.NewDbContext();
        var audit = db.AuditLogs.OrderByDescending(a => a.Id).First();
        Assert.Equal("이벤트 보상", audit.Reason);
    }

    [Fact]
    public async Task Ban_OnSelf_IsRefused()
    {
        using var fixture = new GameFixture();
        var gm = await Flow.JoinAsOperatorAsync(fixture.Core, new FakeTransport(), "gmg13", "운영13", AccessLevels.Admin);

        var outcome = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//ban 운영13 0 자기차단"));

        Assert.False(outcome.Ok);
        Assert.Contains("자기 자신", outcome.Message);
    }

    [Fact]
    public async Task Ban_RequiresAdminLevel()
    {
        using var fixture = new GameFixture();
        var gm = await Flow.JoinAsOperatorAsync(fixture.Core, new FakeTransport(), "gmg14", "운영14", AccessLevels.GM);
        await Flow.JoinAsync(fixture.Core, new FakeTransport(), "gmp14", "대상14");

        var outcome = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//ban 대상14 10 규정 위반"));

        Assert.False(outcome.Ok);
        Assert.Equal(ErrorCode.GmOnly, outcome.Code);
    }

    [Fact]
    public async Task Ban_Temporary_SetsExpiryAndDisconnects()
    {
        using var fixture = new GameFixture();
        var gm = await Flow.JoinAsOperatorAsync(fixture.Core, new FakeTransport(), "gmg15", "운영15", AccessLevels.Admin);
        var victimTransport = new FakeTransport();
        var victim = await Flow.JoinAsync(fixture.Core, victimTransport, "gmp15", "대상15");

        var outcome = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//ban 대상15 10 규정 위반"));

        Assert.True(outcome.Ok, outcome.Message);
        await using var db = fixture.NewDbContext();
        var account = db.Accounts.Single(a => a.Id == victim.AccountId);
        Assert.True(account.IsBanned);
        Assert.NotNull(account.BanUntilUtc);
        Assert.True(victimTransport.Closed || victim.IsClosed);
    }

    [Fact]
    public async Task Unban_ClearsTheFlag()
    {
        using var fixture = new GameFixture();
        var gm = await Flow.JoinAsOperatorAsync(fixture.Core, new FakeTransport(), "gmg16", "운영16", AccessLevels.Admin);
        await Flow.JoinAsync(fixture.Core, new FakeTransport(), "gmp16", "대상16");
        await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//ban 대상16 0 규정 위반"));

        var outcome = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//unban 대상16 복구"));

        Assert.True(outcome.Ok, outcome.Message);
        await using var db = fixture.NewDbContext();
        Assert.False(db.Accounts.Single(a => a.Username == "gmp16").IsBanned);
    }

    [Fact]
    public async Task Kick_OnSelf_IsRefused_ButAnotherPlayerIsDisconnected()
    {
        using var fixture = new GameFixture();
        var gm = await Flow.JoinAsOperatorAsync(fixture.Core, new FakeTransport(), "gmg17", "운영17");
        var otherTransport = new FakeTransport();
        var other = await Flow.JoinAsync(fixture.Core, otherTransport, "gmp17", "대상17");

        var self = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//kick 운영17"));
        Assert.False(self.Ok);

        var kicked = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//kick 대상17 점검"));
        Assert.True(kicked.Ok, kicked.Message);
        Assert.True(otherTransport.Closed || other.IsClosed);
    }

    [Fact]
    public async Task Spawn_AddsMonstersNearTheOperator()
    {
        using var fixture = new GameFixture();
        var gm = await Flow.JoinAsOperatorAsync(fixture.Core, new FakeTransport(), "gmg18", "운영18");
        var before = fixture.Core.World.Entities.Count(e => e.Kind == RedmoonM.Server.World.EntityKind.Monster);

        var outcome = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//spawn 1 3"));

        Assert.True(outcome.Ok, outcome.Message);
        var after = fixture.Core.World.Entities.Count(e => e.Kind == RedmoonM.Server.World.EntityKind.Monster);
        Assert.Equal(before + 3, after);
    }

    [Fact]
    public async Task Kill_OnSelf_IsRefused_AndOnAnotherPlayerKills()
    {
        using var fixture = new GameFixture();
        var gm = await Flow.JoinAsOperatorAsync(fixture.Core, new FakeTransport(), "gmg19", "운영19");
        var victim = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "gmp19", "대상19");

        var self = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//kill 운영19"));
        Assert.False(self.Ok);

        var killed = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//kill 대상19"));
        Assert.True(killed.Ok, killed.Message);
        Assert.True(victim.Dead);
    }

    [Fact]
    public async Task Heal_RestoresHpAndMp()
    {
        using var fixture = new GameFixture();
        var gm = await Flow.JoinAsOperatorAsync(fixture.Core, new FakeTransport(), "gmg20", "운영20");
        gm.Entity!.Hp = 1;
        gm.Player!.Mp = 0;

        var outcome = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//heal"));

        Assert.True(outcome.Ok);
        Assert.Equal(gm.Player.MaxHp, gm.Entity.Hp);
        Assert.Equal(gm.Player.MaxMp, gm.Player.Mp);
    }

    [Fact]
    public async Task Maintenance_On_BlocksLogins_AndOffRestoresThem()
    {
        using var fixture = new GameFixture();
        var gm = await Flow.JoinAsOperatorAsync(fixture.Core, new FakeTransport(), "gmg21", "운영21", AccessLevels.Admin);

        var on = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//maintenance on"));
        Assert.True(on.Ok, on.Message);
        Assert.Equal(ServerPhase.Maintenance, fixture.Core.Phase);

        var blocked = await fixture.Core.LoginAsync(new LoginRequest("later01", "password1", string.Empty), new FakeTransport());
        Assert.False(blocked.Success);
        Assert.Equal(ErrorCode.Maintenance, blocked.Code);

        var off = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//maintenance off"));
        Assert.True(off.Ok);
        Assert.Equal(ServerPhase.Online, fixture.Core.Phase);
    }

    [Fact]
    public async Task Reload_Seed_ReloadsCatalogsFromDisk()
    {
        var seed = SeedDirectory();
        if (seed is null)
        {
            return; // seed directory is not part of the test output; the host verifies this live
        }

        using var fixture = new GameFixture();
        fixture.Core.ConfigureSeedDirectory(seed);
        var gm = await Flow.JoinAsOperatorAsync(fixture.Core, new FakeTransport(), "gmg22", "운영22", AccessLevels.Admin);

        var outcome = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//reload seed"));

        Assert.True(outcome.Ok, outcome.Message);
        Assert.Contains("재적재", outcome.Message);
        Assert.True(SkillCatalog.All.Count >= 100);
    }

    [Fact]
    public async Task Reload_UnknownTarget_Fails()
    {
        using var fixture = new GameFixture();
        var gm = await Flow.JoinAsOperatorAsync(fixture.Core, new FakeTransport(), "gmg23", "운영23", AccessLevels.Admin);

        var outcome = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//reload everything"));
        Assert.False(outcome.Ok);
    }

    [Fact]
    public async Task TeleportAndGoto_MoveTheOperator()
    {
        using var fixture = new GameFixture();
        var gm = await Flow.JoinAsOperatorAsync(fixture.Core, new FakeTransport(), "gmg24", "운영24");
        var other = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "gmp24", "대상24");

        var tp = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//teleport 40 50"));
        Assert.True(tp.Ok, tp.Message);
        Assert.Equal(40, gm.Entity!.X);
        Assert.Equal(50, gm.Entity.Y);

        var go = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//goto 대상24"));
        Assert.True(go.Ok, go.Message);
        Assert.Equal(other.Entity!.X, gm.Entity.X);
        Assert.Equal(other.Entity.Y, gm.Entity.Y);
    }

    [Fact]
    public async Task Recall_MovesAnotherPlayerNextToTheOperator()
    {
        using var fixture = new GameFixture();
        var gm = await Flow.JoinAsOperatorAsync(fixture.Core, new FakeTransport(), "gmg25", "운영25");
        var other = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "gmp25", "대상25");
        await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//teleport 60 60"));

        var outcome = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//recall 대상25"));

        Assert.True(outcome.Ok, outcome.Message);
        Assert.Equal(gm.Entity!.X, other.Entity!.X);
        Assert.Equal(gm.Entity.Y, other.Entity.Y);
    }

    [Fact]
    public async Task AuditChain_DetectsTampering()
    {
        using var fixture = new GameFixture();
        var gm = await Flow.JoinAsOperatorAsync(fixture.Core, new FakeTransport(), "gmg26", "운영26", AccessLevels.Admin);
        await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//gold 운영26 100 검증1"));
        await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//gold 운영26 200 검증2"));

        await using (var db = fixture.NewDbContext())
        {
            Assert.True(AuditChain.Verify(db).Ok);
        }

        await using (var db = fixture.NewDbContext())
        {
            var first = db.AuditLogs.OrderBy(a => a.Id).First();
            first.Reason = "조작된 사유";
            await db.SaveChangesAsync();
        }

        await using (var db = fixture.NewDbContext())
        {
            var verification = AuditChain.Verify(db);
            Assert.False(verification.Ok);
            Assert.NotNull(verification.BrokenId);
        }
    }

    [Fact]
    public async Task AuditRows_CarryTheOperatorsIpAndResult()
    {
        using var fixture = new GameFixture();
        var gm = await Flow.JoinAsOperatorAsync(fixture.Core, new FakeTransport(), "gmg27", "운영27");
        await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//announce 통합 검증 공지"));

        await using var db = fixture.NewDbContext();
        var row = db.AuditLogs.OrderByDescending(a => a.Id).First();
        Assert.Equal("gm_announce", row.Action);
        Assert.False(string.IsNullOrEmpty(row.IpAddress));
    }

    [Fact]
    public void CommandTable_HasUniqueNamesAndDocumentedLevels()
    {
        var names = GmCommandTable.All.Select(c => c.Name).ToList();
        Assert.Equal(names.Count, names.Distinct().Count());
        Assert.All(GmCommandTable.All, c => Assert.False(string.IsNullOrWhiteSpace(c.Usage)));
        Assert.Equal(AccessLevels.Admin, GmCommandTable.Find("ban")!.MinLevel);
        Assert.Equal(AccessLevels.Admin, GmCommandTable.Find("reload")!.MinLevel);
        Assert.Equal(AccessLevels.GM, GmCommandTable.Find("give")!.MinLevel);
    }

    [Fact]
    public async Task Parsing_AcceptsDoubleSlashAndBareWords()
    {
        using var fixture = new GameFixture();
        var gm = await Flow.JoinAsOperatorAsync(fixture.Core, new FakeTransport(), "gmg28", "운영28");

        var viaSlash = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("//stat"));
        var viaBare = await fixture.Core.ExecuteGmCommandAsync(gm, Cmd("stat"));

        Assert.True(viaSlash.Ok);
        Assert.True(viaBare.Ok);
    }
}
