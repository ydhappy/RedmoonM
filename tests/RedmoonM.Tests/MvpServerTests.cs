using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using RedmoonM.Server;
using RedmoonM.Server.Mvp;
using RedmoonM.Server.Seeding;
using RedmoonM.Server.World;
using Xunit;

namespace RedmoonM.Tests;

/// <summary>
/// seed-mvp 프로필로 GameCore 를 세운 픽스처. 생성 시 MVP 카탈로그를 전역에 적용하고,
/// Dispose 에서 레거시 시드로 되돌린다(AssemblyInfo 로 병렬 실행을 끈 상태에서만 쓴다).
/// </summary>
internal sealed class MvpGameFixture : IDisposable
{
    private readonly GameFixture _inner;

    public MvpGameFixture(IRandom? random = null, Action<ServerOptions>? configure = null, MvpSeedBundle? bundle = null)
    {
        SeedTestData.EnsureLoaded();
        var directory = MvpSeedLoader.FindDirectory();
        Assert.NotNull(directory);
        Catalog = bundle is null ? MvpProfile.Activate(directory!) : MvpProfile.Activate(bundle);
        _inner = new GameFixture(random ?? new ScriptedRandom(new[] { 0 }, new[] { 0.5 }), null, configure);
    }

    public MvpCatalog Catalog { get; }

    public GameCore Core => _inner.Core;

    public ServerOptions Options => _inner.Options;

    public GameDbContextHandle Db => new(_inner);

    public void Dispose()
    {
        _inner.Dispose();
        MvpProfile.Deactivate(SeedTestData.Directory);
    }
}

/// <summary>픽스처 DB 를 직접 만질 때 쓰는 얇은 래퍼.</summary>
internal readonly struct GameDbContextHandle
{
    private readonly GameFixture _fixture;

    public GameDbContextHandle(GameFixture fixture) => _fixture = fixture;

    public Microsoft.EntityFrameworkCore.DbContextOptions<RedmoonM.Persistence.GameDbContext> Options => _fixture.DbOptions;

    public RedmoonM.Persistence.GameDbContext New() => _fixture.NewDbContext();
}

/// <summary>
/// MVP 슬라이스 서버 동작: 직업/아이템 제한, 쿨다운, 골드 부족, 인벤토리 가득,
/// NPC 상점 왕복, 퀘스트 5처치 보상, 스폰 좌표.
/// </summary>
public class MvpServerTests
{
    private static ScriptedRandom Deterministic() => new(new[] { 0 }, new[] { 0.5 });

    /// <summary>상인 sell 목록에 아이템을 더한 시드 번들(코드 경로 검증용, 파일은 그대로 둔다).</summary>
    private static MvpSeedBundle WithMerchantStock(params int[] itemIds)
    {
        var directory = MvpSeedLoader.FindDirectory();
        Assert.NotNull(directory);
        var original = MvpSeedLoader.Load(directory!);
        var npcs = original.Npcs
            .Select(npc => npc.Id == 7001
                ? npc with { Sell = npc.Sell.Concat(itemIds).Distinct().ToList() }
                : npc)
            .ToList();
        return original with { Npcs = npcs };
    }

    private static async Task<GameSession> JoinAsync(MvpGameFixture fixture, FakeTransport transport, string account, string name, byte classId = 0)
    {
        var session = await Flow.LoginAsync(fixture.Core, transport, account);
        var characters = await fixture.Core.CreateCharacterAsync(session, new CreateCharacterRequest(name, classId));
        Assert.Equal(ErrorCode.None, characters.Code);
        var character = characters.Characters.Single(c => c.Name == name);
        var enter = await fixture.Core.EnterWorldAsync(session, new EnterWorldRequest(character.Id, 0));
        Assert.True(enter.Success, $"{enter.Code} {enter.Message}");
        return session;
    }

    private static async Task<IReadOnlyList<RedmoonM.Persistence.Entities.InventoryEntry>> InventoryAsync(MvpGameFixture fixture, long characterId)
    {
        await using var db = fixture.Db.New();
        return db.Inventory.Where(i => i.CharacterId == characterId).OrderBy(i => i.Id).ToList();
    }

    /// <summary>소지품에서 코드로 entry id 를 찾는다(상점·사용 테스트용).</summary>
    private static async Task<long> EntryOfAsync(MvpGameFixture fixture, long characterId, string code)
    {
        await using var db = fixture.Db.New();
        var itemId = db.Items.Single(i => i.Code == code).Id;
        return db.Inventory.Single(i => i.CharacterId == characterId && i.ItemId == itemId).Id;
    }

    // ---------------------------------------------------------------- 직업·스탯

    [Fact]
    public async Task CreateCharacter_AllowsOnlyTheFourMvpClasses()
    {
        using var fixture = new MvpGameFixture(configure: options => options.MaxCharactersPerAccount = 6);
        var session = await Flow.LoginAsync(fixture.Core, new FakeTransport(), "mvpclass");

        foreach (var classId in new byte[] { 0, 1, 2, 3 })
        {
            var ok = await fixture.Core.CreateCharacterAsync(session, new CreateCharacterRequest($"직업{classId}", classId));
            Assert.Equal(ErrorCode.None, ok.Code);
        }

        // 0.2.0 의 9계보 중 MVP 에 없는 직업(4)은 만들 수 없다.
        var rejected = await fixture.Core.CreateCharacterAsync(session, new CreateCharacterRequest("없는직업", 4));
        Assert.Equal(ErrorCode.BadRequest, rejected.Code);
        Assert.Equal(4, RedmoonM.Server.Catalogs.ClassCatalog.All.Count);
    }

    [Fact]
    public async Task CreatedKnight_UsesMvpBaseStats()
    {
        using var fixture = new MvpGameFixture();
        var session = await JoinAsync(fixture, new FakeTransport(), "mvpstat", "기사일", 0);
        var player = session.Player!;

        Assert.Equal(180, player.MaxHp);
        Assert.Equal(180, player.Hp);
        Assert.Equal(60, player.MaxMp);
        Assert.Equal(16, player.Str);
        Assert.Equal(10, player.Dex);
        Assert.Equal(16, player.Pow);
        Assert.Equal(6, player.Spr);
        // 2026-12-09: classes.json base.atk 22 · base.def 18 을 그대로 쓴다(시작 키트는 가방에 있고 미장착).
        Assert.Equal(22, player.AttackPhysical);
        Assert.Equal(18, player.Defense);
        Assert.Equal(0.025, player.CriticalChance, 6);
        Assert.Equal(1.2, player.AttacksPerSecond, 6);
    }

    [Fact]
    public void WorldSpawnsLandInsideTheStartVillageOnWalkableTiles()
    {
        using var fixture = new MvpGameFixture();
        var world = fixture.Catalog.World;
        Assert.NotNull(world);

        var monsters = fixture.Core.World.Entities.Where(e => e.Kind == EntityKind.Monster).ToList();
        var npcs = fixture.Core.World.Entities.Where(e => e.Kind == EntityKind.Npc).ToList();

        Assert.Equal(10, monsters.Count);
        Assert.Equal(5, monsters.Select(m => m.TemplateId).Distinct().Count());
        Assert.Equal(3, npcs.Count);
        Assert.Contains(npcs, n => n.Name == "상점 상인");

        // 플라자 상세 배치(16×9)를 시작 마을 지역(dawn_plaza 40×30) 가운데에 얹었으므로,
        // 모든 스폰이 그 지역 안 + world.json 걷는 타일 위에 있어야 한다.
        foreach (var entity in monsters.Concat(npcs))
        {
            var region = world!.RegionAt(entity.X, entity.Y);
            Assert.NotNull(region);
            Assert.Equal("dawn_plaza", region!.Id);
            Assert.True(world.IsWalkable(entity.X, entity.Y),
                $"{entity.Name} ({entity.X},{entity.Y}) tile={world.TileAt(entity.X, entity.Y)} 가 걷는 칸이 아닙니다");
        }
    }

    [Fact]
    public async Task PlayerSpawnsAtTheWorldVillageSpawn()
    {
        using var fixture = new MvpGameFixture();

        // world.json spawns 의 시작 마을 좌표(dawn_plaza 128,140)를 그대로 쓴다.
        var (expectedX, expectedY) = fixture.Catalog.World!.SpawnFor("dawn_plaza")!.Value;
        Assert.Equal(128, expectedX);
        Assert.Equal(140, expectedY);

        var session = await JoinAsync(fixture, new FakeTransport(), "mvppos", "시작점");
        Assert.Equal(expectedX, session.Entity!.X);
        Assert.Equal(expectedY, session.Entity.Y);
        Assert.True(fixture.Catalog.World.IsWalkable(session.Entity.X, session.Entity.Y));
    }

    // ---------------------------------------------------------------- 아이템 착용 제한

    [Fact]
    public async Task Equip_RefusesAnotherClassWeapon()
    {
        using var fixture = new MvpGameFixture();
        var session = await JoinAsync(fixture, new FakeTransport(), "mvpequip", "기사둘", 0);

        await using var db = fixture.Db.New();
        var bow = db.Items.Single(i => i.Code == "short_bow");
        var entry = new RedmoonM.Persistence.Entities.InventoryEntry
        {
            CharacterId = session.Player!.CharacterId,
            ItemId = bow.Id,
            Quantity = 1,
            AcquiredAtUtc = DateTime.UtcNow,
        };
        db.Inventory.Add(entry);
        await db.SaveChangesAsync();

        var refused = await fixture.Core.EquipAsync(session, new EquipRequest(entry.Id, "weapon"));
        Assert.NotNull(refused);
        Assert.False(refused!.Success);
        Assert.Equal(ErrorCode.RequirementNotMet, refused.Code);

        // 자기 직업 무기는 착용된다.
        var sword = await EntryOfAsync(fixture, session.Player.CharacterId, "iron_sword");
        var equipped = await fixture.Core.EquipAsync(session, new EquipRequest(sword, "weapon"));
        Assert.True(equipped!.Success);
        Assert.Equal(36, session.Player.AttackPhysical);   // base 22 + 무쇠 장검 14
    }

    [Fact]
    public async Task Equip_SharedArmorIsAllowedForEveryClass()
    {
        using var fixture = new MvpGameFixture();
        var session = await JoinAsync(fixture, new FakeTransport(), "mvparmor", "사제둘", 3);

        await using var db = fixture.Db.New();
        var armor = db.Items.Single(i => i.Code == "leather_armor");
        var entry = new RedmoonM.Persistence.Entities.InventoryEntry
        {
            CharacterId = session.Player!.CharacterId,
            ItemId = armor.Id,
            Quantity = 1,
            AcquiredAtUtc = DateTime.UtcNow,
        };
        db.Inventory.Add(entry);
        await db.SaveChangesAsync();

        var result = await fixture.Core.EquipAsync(session, new EquipRequest(entry.Id, "chest"));
        Assert.True(result!.Success);
    }

    // ---------------------------------------------------------------- 상점

    [Fact]
    public async Task Interact_ShopNpc_SendsDialogAndStock()
    {
        using var fixture = new MvpGameFixture();
        var transport = new FakeTransport();
        var session = await JoinAsync(fixture, transport, "mvpshop1", "상점손");
        var shopNpc = fixture.Core.World.Entities.First(e => e.Kind == EntityKind.Npc && e.NpcId == 7001);
        session.Entity!.X = shopNpc.X;
        session.Entity.Y = shopNpc.Y + 1;

        var dialog = await fixture.Core.MvpInteractAsync(session, new MvpInteractRequest(7001));

        Assert.NotNull(dialog);
        Assert.Equal(7001, dialog!.NpcId);
        Assert.Equal(MvpNpcKinds.Shop, dialog.Kind);
        Assert.Equal("무엇을 사시겠습니까?", dialog.Text);
        Assert.Contains("상점 열기", dialog.Options);

        var shopList = transport.Last(Opcode.MvpShopList);
        Assert.NotNull(shopList);
        var list = MvpShopListResponse.Parse(shopList!.Value.Body);
        Assert.Equal(7, list.Items.Count);
        Assert.Equal(new[] { 2001, 2002, 1003, 1001, 1004, 1005, 1002 }, list.Items.Select(i => i.ItemId));
        Assert.Equal(4, list.Items.Single(i => i.ItemId == 2001).SellPrice);
    }

    [Fact]
    public async Task Interact_FarNpc_IsRefused()
    {
        using var fixture = new MvpGameFixture();
        var transport = new FakeTransport();
        var session = await JoinAsync(fixture, transport, "mvpshop2", "먼손");

        var dialog = await fixture.Core.MvpInteractAsync(session, new MvpInteractRequest(7002));
        Assert.Null(dialog);
        var error = transport.Last(Opcode.ErrorResult);
        Assert.NotNull(error);
        Assert.Contains("E17", ErrorResult.Parse(error!.Value.Body).Message);
    }

    [Fact]
    public async Task ShopBuyThenSell_RoundTripsGoldWith35PercentSellPrice()
    {
        using var fixture = new MvpGameFixture();
        var transport = new FakeTransport();
        var session = await JoinAsync(fixture, transport, "mvptrade", "왕복손");
        session.Player!.Gold = 1000;

        var buy = await fixture.Core.MvpShopBuyAsync(session, new MvpShopBuyRequest(2001, 2, "t-buy-roundtrip"));
        Assert.True(buy!.Success);
        Assert.Equal(1000 - 20, session.Player.Gold);

        var inventory = await fixture.Core.MvpInventoryAsync(session);
        var potion = inventory!.Items.Single(i => i.ItemId == 2001);
        Assert.Equal(2, potion.Quantity);
        Assert.Equal(4, potion.SellPrice);          // 10 × 0.35 = 3.5 → 4
        Assert.True(potion.Slot >= 1);

        var sell = await fixture.Core.MvpShopSellAsync(session, new MvpShopSellRequest(potion.Slot, 1, "t-sell-roundtrip"));
        Assert.True(sell!.Success);
        Assert.Equal(1000 - 20 + 4, session.Player.Gold);

        var after = await fixture.Core.MvpInventoryAsync(session);
        Assert.Equal(1, after!.Items.Single(i => i.ItemId == 2001).Quantity);
    }

    [Fact]
    public async Task ShopBuy_OtherClassGear_IsRefusedWithE20()
    {
        // 정본 상인 재고에 단궁(1004, 궁수 전용)이 들어 있다. 기사가 사면 E20 으로 거절돼야 한다
        // (재고를 명시적으로 고정해 시드가 바뀌어도 이 경로가 계속 검증되게 한다).
        var bundle = WithMerchantStock(1004);
        using var fixture = new MvpGameFixture(bundle: bundle);
        var transport = new FakeTransport();
        var session = await JoinAsync(fixture, transport, "mvpclass2", "기사셋", 0);
        session.Player!.Gold = 5000;

        var refused = await fixture.Core.MvpShopBuyAsync(session, new MvpShopBuyRequest(1004, 1, "t-buy-class"));

        Assert.False(refused!.Success);
        Assert.Equal(ErrorCode.ClassMismatch, refused.Code);
        var error = transport.Last(Opcode.ErrorResult);
        Assert.Contains("E20", ErrorResult.Parse(error!.Value.Body).Message);
        Assert.Equal(5000, session.Player.Gold);
    }

    [Fact]
    public async Task ShopBuy_WithoutEnoughGold_IsRefusedWithE21()
    {
        using var fixture = new MvpGameFixture();
        var transport = new FakeTransport();
        var session = await JoinAsync(fixture, transport, "mvpgold", "가난손");
        session.Player!.Gold = 100;

        var refused = await fixture.Core.MvpShopBuyAsync(session, new MvpShopBuyRequest(1003, 1, "t-buy-gold"));

        Assert.False(refused!.Success);
        Assert.Equal(ErrorCode.NotEnoughGold, refused.Code);
        Assert.Contains("E21", ErrorResult.Parse(transport.Last(Opcode.ErrorResult)!.Value.Body).Message);
        Assert.Equal(100, session.Player.Gold);
    }

    [Fact]
    public async Task ShopBuy_WhenBagIsFull_IsRefusedWithE22()
    {
        using var fixture = new MvpGameFixture(configure: options => options.MaxInventorySlots = 2);
        var transport = new FakeTransport();
        var session = await JoinAsync(fixture, transport, "mvpfull", "가득손");
        session.Player!.Gold = 5000;

        // 시작 키트가 2칸(무기·상의)을 이미 채운다.
        var slots = await InventoryAsync(fixture, session.Player.CharacterId);
        Assert.True(slots.Count >= 2);

        var refused = await fixture.Core.MvpShopBuyAsync(session, new MvpShopBuyRequest(2001, 1, "t-buy-pot"));

        Assert.False(refused!.Success);
        Assert.Equal(ErrorCode.InventoryFull, refused.Code);
        Assert.Contains("E22", ErrorResult.Parse(transport.Last(Opcode.ErrorResult)!.Value.Body).Message);
    }

    [Fact]
    public async Task ShopBuy_NonShopItem_IsRefused()
    {
        using var fixture = new MvpGameFixture();
        var transport = new FakeTransport();
        var session = await JoinAsync(fixture, transport, "mvpshop3", "상점셋");
        session.Player!.Gold = 5000;

        // 홍옥(3002)은 어느 상인도 팔지 않는다.
        var refused = await fixture.Core.MvpShopBuyAsync(session, new MvpShopBuyRequest(3002, 1, "t-buy-etc"));
        Assert.False(refused!.Success);
        Assert.Equal(ErrorCode.ItemNotFound, refused.Code);
    }

    // ---------------------------------------------------------------- 스킬

    [Fact]
    public async Task UseSkill_OtherClassSkill_IsRefusedWithE20()
    {
        using var fixture = new MvpGameFixture();
        var transport = new FakeTransport();
        var session = await JoinAsync(fixture, transport, "mvpskill1", "기사넷", 0);

        var refused = await fixture.Core.MvpUseSkillAsync(session, new MvpUseSkillRequest(10021, 0));

        Assert.False(refused!.Success);
        Assert.Equal(ErrorCode.ClassMismatch, refused.Code);
        Assert.Contains("E20", ErrorResult.Parse(transport.Last(Opcode.ErrorResult)!.Value.Body).Message);
        Assert.Equal(60, session.Player!.Mp);
    }

    [Fact]
    public async Task UseSkill_WithinCooldown_IsRefusedWithE11()
    {
        using var fixture = new MvpGameFixture();
        var transport = new FakeTransport();
        var session = await JoinAsync(fixture, transport, "mvpskill2", "기사다섯", 0);

        var monster = fixture.Core.World.Entities.First(e => e.Kind == EntityKind.Monster && e.TemplateId == 5003);
        monster.X = session.Entity!.X + 1;
        monster.Y = session.Entity.Y;
        monster.Hp = monster.MaxHp;

        var first = await fixture.Core.MvpUseSkillAsync(session, new MvpUseSkillRequest(10001, monster.Id));
        Assert.True(first!.Success);
        Assert.Equal(60 - 12, session.Player!.Mp);

        var second = await fixture.Core.MvpUseSkillAsync(session, new MvpUseSkillRequest(10001, monster.Id));
        Assert.False(second!.Success);
        Assert.Equal(ErrorCode.OnCooldown, second.Code);
        Assert.Contains("E11", ErrorResult.Parse(transport.Last(Opcode.ErrorResult)!.Value.Body).Message);

        var effect = transport.Last(Opcode.MvpEffect);
        Assert.NotNull(effect);
        var parsed = MvpEffectResponse.Parse(effect!.Value.Body);
        Assert.Equal(10001, parsed.SkillId);
        Assert.Single(parsed.Targets);
        Assert.True(parsed.Targets[0].Damage > 0);
    }

    [Fact]
    public async Task UseSkill_KillsMonsterAndGrantsMvpRewards()
    {
        using var fixture = new MvpGameFixture();
        var transport = new FakeTransport();
        var session = await JoinAsync(fixture, transport, "mvpskill3", "기사여섯", 0);

        var monster = fixture.Core.World.Entities.First(e => e.Kind == EntityKind.Monster && e.TemplateId == 5003);
        monster.X = session.Entity!.X + 1;
        monster.Y = session.Entity.Y;
        monster.Hp = 1;

        var result = await fixture.Core.MvpUseSkillAsync(session, new MvpUseSkillRequest(10001, monster.Id));

        Assert.True(result!.Success);
        Assert.True(result.Killed);
        Assert.Equal(8, session.Player!.Exp);        // 풀슬라임 exp 8
        Assert.Equal(2, session.Player.Gold);        // gold 2 × rand(0.8,1.2)=1.0
        Assert.Contains(session.PendingEvents, e => e.Contains("처치"));
        Assert.True(monster.Hp == 0);
    }

    [Fact]
    public async Task UseSkill_WithoutEnoughMp_IsRefused()
    {
        using var fixture = new MvpGameFixture();
        var transport = new FakeTransport();
        var session = await JoinAsync(fixture, transport, "mvpskill4", "기사일곱", 0);
        session.Player!.Mp = 0;

        var monster = fixture.Core.World.Entities.First(e => e.Kind == EntityKind.Monster);
        var refused = await fixture.Core.MvpUseSkillAsync(session, new MvpUseSkillRequest(10001, monster.Id));

        Assert.False(refused!.Success);
        Assert.Equal(ErrorCode.NotEnoughMp, refused.Code);
    }

    [Fact]
    public async Task MageFireball_UsesMagicMitigation()
    {
        using var fixture = new MvpGameFixture();
        var transport = new FakeTransport();
        var session = await JoinAsync(fixture, transport, "mvpmage", "마법하나", 2);

        var monster = fixture.Core.World.Entities.First(e => e.Kind == EntityKind.Monster && e.TemplateId == 5003);
        monster.X = session.Entity!.X + 1;
        monster.Y = session.Entity.Y;

        var before = monster.Hp;
        var result = await fixture.Core.MvpUseSkillAsync(session, new MvpUseSkillRequest(10021, monster.Id));
        var damage = before - monster.Hp;

        Assert.True(result!.Success);
        // 2026-12-09: matk = classes.json base.matk 26, power 405, mdef 1 → 26 × 4.05 × (1 − 1/141) ≈ 104.6 → 105
        Assert.Equal(105, damage);
    }

    // ---------------------------------------------------------------- 퀘스트

    [Fact]
    public async Task Quest_AcceptThenFiveKills_PaysTheSeedReward()
    {
        using var fixture = new MvpGameFixture();
        var transport = new FakeTransport();
        var session = await JoinAsync(fixture, transport, "mvpquest", "퀘스트손", 0);
        var goldBefore = session.Player!.Gold;
        var expBefore = session.Player.Exp;

        var accepted = await fixture.Core.MvpQuestAcceptAsync(session, new MvpQuestAcceptRequest(9001));
        Assert.True(accepted!.Success);
        Assert.Equal(MvpQuestStates.Active, accepted.State);
        Assert.Equal(5, accepted.Goal);

        var update = transport.Last(Opcode.MvpQuestUpdate);
        Assert.NotNull(update);
        Assert.Equal(0, MvpQuestUpdate.Parse(update!.Value.Body).Progress);

        // 목표 몬스터(5001 들늑대) 5마리를 한 마리씩 처치한다.
        for (var i = 0; i < 5; i++)
        {
            var wolf = fixture.Core.World.SpawnMonster(
                fixture.Core.World.Template(5001)!, session.Entity!.X + 1, session.Entity.Y);
            wolf.Hp = 1;
            session.LastAttackAtMs = 0;
            var outcome = await fixture.Core.AttackAsync(session, new AttackRequest(wolf.Id, (ushort)i));
            Assert.NotNull(outcome);
            Assert.True(outcome!.Value.Killed);
        }

        var final = transport.Frames.Where(f => f.Opcode == Opcode.MvpQuestUpdate).ToList();
        var last = MvpQuestUpdate.Parse(final[^1].Body);
        Assert.Equal(9001, last.QuestId);
        Assert.Equal(5, last.Progress);
        Assert.Equal(5, last.Goal);
        Assert.Equal(MvpQuestStates.Rewarded, last.State);

        Assert.Equal(goldBefore + 5 * 2 + 180, session.Player.Gold);     // 늑대 gold 2 + 보상 180
        // exp: 늑대 5 × 17 + 보상 260 = 345 → L1 60, L2 176 을 넘겨 Lv3 · 잔여 109
        Assert.Equal(3, session.Player.Level);
        Assert.Equal(expBefore + 345 - 60 - 176, session.Player.Exp);
        Assert.Contains(session.PendingEvents, e => e.Contains("퀘스트 완료"));
    }

    [Fact]
    public async Task Quest_OtherMonsters_DoNotAdvanceProgress()
    {
        using var fixture = new MvpGameFixture();
        var transport = new FakeTransport();
        var session = await JoinAsync(fixture, transport, "mvpquest2", "퀘스트둘", 0);

        var accepted = await fixture.Core.MvpQuestAcceptAsync(session, new MvpQuestAcceptRequest(9001));
        Assert.True(accepted!.Success);

        var slime = fixture.Core.World.SpawnMonster(fixture.Core.World.Template(5003)!, session.Entity!.X + 1, session.Entity.Y);
        slime.Hp = 1;
        session.LastAttackAtMs = 0;
        var outcome = await fixture.Core.AttackAsync(session, new AttackRequest(slime.Id, 1));
        Assert.True(outcome!.Value.Killed);

        await using var db = fixture.Db.New();
        var row = db.QuestProgress.Single(q => q.CharacterId == session.Player!.CharacterId && q.QuestId == 9001);
        Assert.Equal(0, row.Progress);
        Assert.Equal(MvpQuestStates.Active, row.State);
    }

    [Fact]
    public async Task Quest_UnknownId_IsRefused()
    {
        using var fixture = new MvpGameFixture();
        var transport = new FakeTransport();
        var session = await JoinAsync(fixture, transport, "mvpquest3", "퀘스트셋", 0);

        var refused = await fixture.Core.MvpQuestAcceptAsync(session, new MvpQuestAcceptRequest(1234));
        Assert.False(refused!.Success);
        Assert.Equal(ErrorCode.QuestNotFound, refused.Code);
    }

    [Fact]
    public async Task Interact_Elder_ShowsQuestAndTalkNpcSpeaksOneLine()
    {
        using var fixture = new MvpGameFixture();
        var transport = new FakeTransport();
        var session = await JoinAsync(fixture, transport, "mvpnpc", "마을손");

        var elderNpc = fixture.Core.World.Entities.First(e => e.Kind == EntityKind.Npc && e.NpcId == 7002);
        session.Entity!.X = elderNpc.X;
        session.Entity.Y = elderNpc.Y + 1;
        var elder = await fixture.Core.MvpInteractAsync(session, new MvpInteractRequest(7002));
        Assert.NotNull(elder);
        Assert.Equal(MvpNpcKinds.Quest, elder!.Kind);
        Assert.Contains("들늑대", elder.Text);
        Assert.Contains("퀘스트 수락", elder.Options);
        Assert.NotNull(transport.Last(Opcode.MvpQuestUpdate));

        var villagerNpc = fixture.Core.World.Entities.First(e => e.Kind == EntityKind.Npc && e.NpcId == 7003);
        session.Entity.X = villagerNpc.X;
        session.Entity.Y = villagerNpc.Y + 1;
        var villager = await fixture.Core.MvpInteractAsync(session, new MvpInteractRequest(7003));
        Assert.NotNull(villager);
        Assert.Equal(MvpNpcKinds.Talk, villager!.Kind);
        Assert.Equal("요즘 광장에 사람이 많아졌어요.", villager.Text);
    }

    [Fact]
    public async Task Attack_Npc_IsRefused()
    {
        using var fixture = new MvpGameFixture();
        var transport = new FakeTransport();
        var session = await JoinAsync(fixture, transport, "mvpnpc2", "마을둘");

        var npc = fixture.Core.World.Entities.First(e => e.Kind == EntityKind.Npc && e.NpcId == 7003);
        session.Entity!.X = npc.X;
        session.Entity.Y = npc.Y + 1;

        var outcome = await fixture.Core.AttackAsync(session, new AttackRequest(npc.Id, 1));
        Assert.Null(outcome);
        Assert.Equal(ErrorCode.BadRequest, ErrorResult.Parse(transport.Last(Opcode.ErrorResult)!.Value.Body).Code);
    }

    [Fact]
    public async Task Consumable_AppliesSeedEffect()
    {
        using var fixture = new MvpGameFixture();
        var transport = new FakeTransport();
        var session = await JoinAsync(fixture, transport, "mvppotion", "물약손", 0);
        session.Player!.Gold = 1000;
        session.Entity!.Hp = 50;
        session.Player.Hp = 50;

        await fixture.Core.MvpShopBuyAsync(session, new MvpShopBuyRequest(2001, 1, "t-buy-pot"));
        var potionEntry = await EntryOfAsync(fixture, session.Player.CharacterId, "potion_hp_s");

        var update = await fixture.Core.UseItemAsync(session, new UseItemRequest(potionEntry, 1));
        Assert.NotNull(update);
        Assert.Equal(170, session.Player.Hp);      // 50 + 120
        Assert.Equal(170, session.Entity.Hp);
        Assert.DoesNotContain(await InventoryAsync(fixture, session.Player.CharacterId), e => e.Id == potionEntry);
    }

    [Fact]
    public async Task Attack_RespectsMvpAttackSpeed()
    {
        using var fixture = new MvpGameFixture();
        var transport = new FakeTransport();
        var session = await JoinAsync(fixture, transport, "mvpspeed", "속도손", 0);

        var monster = fixture.Core.World.Entities.First(e => e.Kind == EntityKind.Monster);
        monster.X = session.Entity!.X + 1;
        monster.Y = session.Entity.Y;
        monster.Hp = monster.MaxHp;

        var first = await fixture.Core.AttackAsync(session, new AttackRequest(monster.Id, 1));
        Assert.NotNull(first);

        // 기사 공격 속도 1.2/s → 833ms 안의 연타는 E11 로 거절된다.
        var second = await fixture.Core.AttackAsync(session, new AttackRequest(monster.Id, 2));
        Assert.Null(second);
        var error = ErrorResult.Parse(transport.Last(Opcode.ErrorResult)!.Value.Body);
        Assert.Equal(ErrorCode.OnCooldown, error.Code);
        Assert.Contains("E11", error.Message);
    }
}
