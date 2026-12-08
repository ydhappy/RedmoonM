using Microsoft.EntityFrameworkCore;
using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using RedmoonM.Server;
using RedmoonM.Server.Economy;
using RedmoonM.Server.World;
using Xunit;

namespace RedmoonM.Tests;

/// <summary>
/// 재화 원장 멱등성 — 표준 SV-09. 같은 요청 키 2회 → 반영 1회·응답 동일,
/// 다른 키 동시 2건 → 합계 정확, 키 없음 → 거부, 처치 보상 중복 지급 방지.
/// </summary>
public class MvpEconomyLedgerTests
{
    private static async Task<GameSession> JoinAsync(MvpGameFixture fixture, string account, string name)
    {
        var session = await Flow.LoginAsync(fixture.Core, new FakeTransport(), account);
        var list = await fixture.Core.CreateCharacterAsync(session, new CreateCharacterRequest(name, 0));
        var character = list.Characters.Single(c => c.Name == name);
        var enter = await fixture.Core.EnterWorldAsync(session, new EnterWorldRequest(character.Id, 0));
        Assert.True(enter.Success, enter.Message);
        return session;
    }

    [Fact]
    public async Task ShopBuy_SameRequestIdTwice_DeductsGoldOnce()
    {
        using var fixture = new MvpGameFixture();
        var session = await JoinAsync(fixture, "ledger01", "원장하나");
        session.Player!.Gold = 1000;

        var first = await fixture.Core.MvpShopBuyAsync(session, new MvpShopBuyRequest(2001, 2, "buy-key-1"));
        var second = await fixture.Core.MvpShopBuyAsync(session, new MvpShopBuyRequest(2001, 2, "buy-key-1"));

        Assert.True(first!.Success);
        Assert.NotNull(second);
        Assert.Equal(first.Code, second!.Code);
        Assert.Equal(first.Message, second.Message);
        Assert.Equal(first.Gold, second.Gold);
        Assert.Equal(first.ItemId, second.ItemId);
        Assert.Equal(first.Quantity, second.Quantity);

        Assert.Equal(1000 - 20, session.Player.Gold);       // 10 × 2 = 20, 한 번만 차감
        var bag = await fixture.Core.MvpInventoryAsync(session);
        Assert.Equal(2, bag!.Items.Single(i => i.ItemId == 2001).Quantity); // 두 번 더해지지 않음
    }

    [Fact]
    public async Task ShopBuy_DifferentRequestIds_BothApply()
    {
        using var fixture = new MvpGameFixture();
        var session = await JoinAsync(fixture, "ledger02", "원장둘");
        session.Player!.Gold = 1000;

        var a = await fixture.Core.MvpShopBuyAsync(session, new MvpShopBuyRequest(2001, 1, "buy-key-a"));
        var b = await fixture.Core.MvpShopBuyAsync(session, new MvpShopBuyRequest(2001, 1, "buy-key-b"));

        Assert.True(a!.Success);
        Assert.True(b!.Success);
        Assert.Equal(1000 - 20, session.Player.Gold);
    }

    [Fact]
    public async Task ShopSell_SameRequestIdTwice_AddsGoldOnce()
    {
        using var fixture = new MvpGameFixture();
        var session = await JoinAsync(fixture, "ledger03", "원장셋");
        session.Player!.Gold = 1000;

        await fixture.Core.MvpShopBuyAsync(session, new MvpShopBuyRequest(2001, 1, "sell-setup"));
        var bag = await fixture.Core.MvpInventoryAsync(session);
        var slot = bag!.Items.Single(i => i.ItemId == 2001).Slot;
        var goldBefore = session.Player.Gold;

        var first = await fixture.Core.MvpShopSellAsync(session, new MvpShopSellRequest(slot, 1, "sell-key-1"));
        var second = await fixture.Core.MvpShopSellAsync(session, new MvpShopSellRequest(slot, 1, "sell-key-1"));

        Assert.True(first!.Success);
        Assert.Equal(first.Gold, second!.Gold);
        Assert.Equal(goldBefore + 4, session.Player.Gold);   // 10 × 0.35 = 3.5 → 4, 한 번만
    }

    [Fact]
    public async Task ShopBuy_WithoutRequestId_IsRefused()
    {
        using var fixture = new MvpGameFixture();
        var session = await JoinAsync(fixture, "ledger04", "원장넷");
        session.Player!.Gold = 1000;

        var refused = await fixture.Core.MvpShopBuyAsync(session, new MvpShopBuyRequest(2001, 1));

        Assert.False(refused!.Success);
        Assert.Equal(ErrorCode.BadRequest, refused.Code);
        Assert.Equal(1000, session.Player.Gold);
    }

    [Fact]
    public async Task ConcurrentDifferentKeys_TotalIsExact()
    {
        using var fixture = new MvpGameFixture();
        var session = await JoinAsync(fixture, "ledger05", "원장다섯");
        session.Player!.Gold = 10_000;

        // 같은 캐릭터에 서로 다른 키 5건을 동시에 보낸다(10 × 5 = 50).
        var tasks = Enumerable.Range(0, 5)
            .Select(i => fixture.Core.MvpShopBuyAsync(session, new MvpShopBuyRequest(2001, 1, $"concurrent-{i}")))
            .ToList();
        var results = await Task.WhenAll(tasks);

        Assert.All(results, r => Assert.True(r!.Success));
        Assert.Equal(10_000 - 50, session.Player.Gold);

        var bag = await fixture.Core.MvpInventoryAsync(session);
        Assert.Equal(5, bag!.Items.Single(i => i.ItemId == 2001).Quantity);
    }

    [Fact]
    public async Task ConcurrentSameKey_AppliesOnce()
    {
        using var fixture = new MvpGameFixture();
        var session = await JoinAsync(fixture, "ledger06", "원장여섯");
        session.Player!.Gold = 1000;

        var tasks = Enumerable.Range(0, 4)
            .Select(_ => fixture.Core.MvpShopBuyAsync(session, new MvpShopBuyRequest(2001, 1, "same-key-race")))
            .ToList();
        var results = await Task.WhenAll(tasks);

        Assert.All(results, r => Assert.True(r!.Success));
        Assert.Equal(1000 - 10, session.Player.Gold);
    }

    [Fact]
    public async Task Ledger_StoresKindHashAndExpiryWindow()
    {
        using var fixture = new MvpGameFixture();
        var session = await JoinAsync(fixture, "ledger07", "원장일곱");
        session.Player!.Gold = 1000;

        await fixture.Core.MvpShopBuyAsync(session, new MvpShopBuyRequest(2001, 1, "ledger-row"));

        await using var db = fixture.Db.New();
        var row = db.EconomyIdempotency.Single(e => e.RequestKey == "ledger-row");
        Assert.Equal(session.Player.CharacterId, row.CharacterId);
        Assert.Equal(EconomyLedger.KindShopBuy, row.Kind);
        Assert.False(string.IsNullOrWhiteSpace(row.ResultHash));
        Assert.Equal(32, row.ResultHash.Length);
        Assert.Contains("\"Success\":true", row.ResultJson);
        Assert.True(DateTime.UtcNow - row.CreatedAtUtc < TimeSpan.FromMinutes(1));
        Assert.Equal(TimeSpan.FromHours(24), EconomyLedger.Retention);
    }

    [Fact]
    public async Task KillReward_IsNotPaidTwiceForTheSameKill()
    {
        using var fixture = new MvpGameFixture();
        var session = await JoinAsync(fixture, "ledger08", "원장여덟");

        var monster = fixture.Core.World.Entities.First(e => e.Kind == EntityKind.Monster && e.TemplateId == 5003);
        monster.X = session.Entity!.X + 1;
        monster.Y = session.Entity.Y;
        monster.Hp = 1;

        session.LastAttackAtMs = 0;
        var outcome = await fixture.Core.AttackAsync(session, new AttackRequest(monster.Id, 1));
        Assert.True(outcome!.Value.Killed);
        var expAfterKill = session.Player!.Exp;
        var goldAfterKill = session.Player.Gold;

        // 같은 처치를 한 번 더 처리해도(중복 패킷·재시도) 보상은 다시 들어가지 않는다.
        var reward = await fixture.Core.RewardMonsterKillAsync(session, monster, default);

        Assert.Equal(expAfterKill, session.Player.Exp);
        Assert.Equal(goldAfterKill, session.Player.Gold);
        Assert.Equal(8, reward.Exp);   // 첫 처리 결과를 그대로 돌려준다
    }

    // ---------------------------------------------------------------- 2026-12-09 정적 검수 보완 5건

    /// <summary>
    /// B1/B2/B3: 원장 기록과 잔액 변경은 한 트랜잭션이다. 저장이 실패하면 잔액·소지품·원장 어느 것도
    /// 커밋되지 않고, 응답은 성공으로 보이지 않는다(메모리 잔액도 되돌린다).
    /// </summary>
    [Fact]
    public async Task ShopBuy_WhenTheCommitFails_NothingIsCommittedAndTheBalanceIsRestored()
    {
        using var fixture = new MvpGameFixture();
        var session = await JoinAsync(fixture, "ledger09", "원장아홉");
        var characterId = session.Player!.CharacterId;
        await SetGoldAsync(fixture, session, 1000);

        fixture.Core.EconomyCommitFault = _ => throw new DbUpdateException("forced commit failure");
        try
        {
            var result = await fixture.Core.MvpShopBuyAsync(session, new MvpShopBuyRequest(2001, 1, "forced-fail"));

            Assert.False(result!.Success);
            Assert.Equal(ErrorCode.InternalError, result.Code);
            Assert.Equal(1000, session.Player.Gold);
        }
        finally
        {
            fixture.Core.EconomyCommitFault = null;
        }

        await using var db = fixture.Db.New();
        Assert.Equal(1000, db.Characters.Single(c => c.Id == characterId).Gold);
        Assert.Equal(0, db.Inventory.Count(i => i.CharacterId == characterId && i.ItemId == db.Items.Single(x => x.Code == "hp_potion").Id));
        Assert.Equal(0, db.EconomyIdempotency.Count(e => e.RequestKey == "forced-fail"));
    }

    /// <summary>
    /// B3: 같은 키를 다른 프로세스가 먼저 처리해 커밋이 유니크 키로 실패하면, 그 첫 결과(영수증)를
    /// 정본으로 돌려주고 이 세션의 잔액은 두 번 차감하지 않는다.
    /// </summary>
    [Fact]
    public async Task ShopBuy_WhenAnotherWriterWonTheKey_ReplaysTheCanonicalResult()
    {
        using var fixture = new MvpGameFixture();
        var session = await JoinAsync(fixture, "ledger10", "원장열");
        var characterId = session.Player!.CharacterId;
        await SetGoldAsync(fixture, session, 1000);

        var canonical = new MvpTradeResult(true, ErrorCode.None, "다른 서버가 먼저 처리", 500, 2001, 1);
        fixture.Core.EconomyCommitFault = async _ =>
        {
            await using var other = fixture.Db.New();
            other.EconomyIdempotency.Add(EconomyLedger.CreateRow(characterId, "won-key",
                EconomyLedger.KindShopBuy, EconomyLedger.DirectionDebit, -10, canonical));
            await other.SaveChangesAsync();
            throw new DbUpdateException("unique key lost");
        };

        MvpTradeResult? result;
        try
        {
            result = await fixture.Core.MvpShopBuyAsync(session, new MvpShopBuyRequest(2001, 1, "won-key"));
        }
        finally
        {
            fixture.Core.EconomyCommitFault = null;
        }

        Assert.True(result!.Success);
        Assert.Equal("다른 서버가 먼저 처리", result.Message);
        Assert.Equal(500, result.Gold);
        Assert.Equal(1000, session.Player.Gold);       // 이 세션은 차감하지 않았다

        await using var db = fixture.Db.New();
        Assert.Equal(1000, db.Characters.Single(c => c.Id == characterId).Gold);
        Assert.Single(db.EconomyIdempotency.Where(e => e.CharacterId == characterId && e.RequestKey == "won-key"));
    }

    /// <summary>B4: 원장 행에 흐름 구분(지급·차감·보상)과 골드 증감이 남고, 종류별 집계가 한 번에 나온다.</summary>
    [Fact]
    public async Task Ledger_RecordsDirectionAndGoldDelta_AndSummarisesByKind()
    {
        using var fixture = new MvpGameFixture();
        var session = await JoinAsync(fixture, "ledger11", "원장열하나");
        var characterId = session.Player!.CharacterId;
        await SetGoldAsync(fixture, session, 1000);

        await fixture.Core.MvpShopBuyAsync(session, new MvpShopBuyRequest(2001, 2, "dir-buy"));   // 20 지급
        var bag = await fixture.Core.MvpInventoryAsync(session);
        var slot = bag!.Items.Single(i => i.ItemId == 2001).Slot;
        await fixture.Core.MvpShopSellAsync(session, new MvpShopSellRequest(slot, 1, "dir-sell")); // 4 차감

        var monster = fixture.Core.World.Entities.First(e => e.Kind == EntityKind.Monster && e.TemplateId == 5003);
        monster.X = session.Entity!.X + 1;
        monster.Y = session.Entity.Y;
        monster.Hp = 1;
        session.LastAttackAtMs = 0;
        var outcome = await fixture.Core.AttackAsync(session, new AttackRequest(monster.Id, 1));
        Assert.True(outcome!.Value.Killed);

        await using var db = fixture.Db.New();
        var buy = db.EconomyIdempotency.Single(e => e.RequestKey == "dir-buy");
        Assert.Equal(EconomyLedger.DirectionDebit, buy.Direction);
        Assert.Equal(-20, buy.GoldDelta);

        var sell = db.EconomyIdempotency.Single(e => e.RequestKey == "dir-sell");
        Assert.Equal(EconomyLedger.DirectionCredit, sell.Direction);
        Assert.Equal(4, sell.GoldDelta);

        var reward = db.EconomyIdempotency.Single(e => e.Kind == EconomyLedger.KindKillReward);
        Assert.Equal(EconomyLedger.DirectionReward, reward.Direction);
        Assert.Equal(2, reward.GoldDelta);

        var summary = await EconomyLedger.SummaryAsync(db, characterId, DateTime.UtcNow.AddMinutes(-5));
        Assert.Contains(summary, r => r.Direction == EconomyLedger.DirectionDebit && r.Kind == EconomyLedger.KindShopBuy
                                      && r.Count == 1 && r.GoldDelta == -20);
        Assert.Contains(summary, r => r.Direction == EconomyLedger.DirectionCredit && r.Kind == EconomyLedger.KindShopSell
                                      && r.Count == 1 && r.GoldDelta == 4);
        Assert.Contains(summary, r => r.Direction == EconomyLedger.DirectionReward && r.Kind == EconomyLedger.KindKillReward
                                      && r.Count == 1 && r.GoldDelta == 2);
    }

    /// <summary>
    /// B5: 같은 캐릭터가 두 세션(서로 다른 GameCore = 같은 DB)에서 동시에 처치해도 두 보상이 모두 남는다.
    /// 예전에는 각 세션이 전체 행을 써서 나중 저장이 먼저 저장한 보상을 덮어썼다(lost update).
    /// </summary>
    [Fact]
    public async Task KillRewards_FromTwoSessionsOfOneCharacter_AreBothKept()
    {
        using var fixture = new MvpGameFixture();
        var sessionA = await JoinAsync(fixture, "ledger12", "원장열둘");
        var characterId = sessionA.Player!.CharacterId;
        await SetGoldAsync(fixture, sessionA, 100);

        // 같은 DB 를 보는 두 번째 서버 인스턴스(중복 접속 상황과 같다).
        var coreB = new GameCore(fixture.Db.Options, fixture.Options);
        var sessionB = await Flow.LoginAsync(coreB, new FakeTransport(), "ledger12");
        var enter = await coreB.EnterWorldAsync(sessionB, new EnterWorldRequest(characterId, 0));
        Assert.True(enter.Success, enter.Message);
        sessionB.Player!.Gold = 100;

        var monsterA = fixture.Core.World.Entities.Where(e => e.Kind == EntityKind.Monster).OrderBy(e => e.Id).First();
        var monsterB = coreB.World.Entities.Where(e => e.Kind == EntityKind.Monster).OrderBy(e => e.Id).Skip(1).First();
        Assert.NotEqual(monsterA.Id, monsterB.Id);

        var both = await Task.WhenAll(
            fixture.Core.RewardMonsterKillAsync(sessionA, monsterA, default),
            coreB.RewardMonsterKillAsync(sessionB, monsterB, default));

        Assert.Equal(4, both.Sum(r => r.Gold));     // 2 + 2

        await using var db = fixture.Db.New();
        Assert.Equal(104, db.Characters.Single(c => c.Id == characterId).Gold);   // 둘 다 남는다
        Assert.Equal(2, db.EconomyIdempotency.Count(e => e.Kind == EconomyLedger.KindKillReward));
    }

    private static async Task SetGoldAsync(MvpGameFixture fixture, GameSession session, long gold)
    {
        await using var db = fixture.Db.New();
        var character = db.Characters.Single(c => c.Id == session.Player!.CharacterId);
        character.Gold = gold;
        await db.SaveChangesAsync();

        session.Player!.Gold = gold;
        session.LastPersistedGold = gold;
    }

    /// <summary>
    /// 동시성 실측표(스크립트 scripts/economy-concurrency.sh 가 이 테스트를 돌린다).
    /// (1) 같은 requestId 4동시, (2) 다른 requestId 4동시 — 한 프로세스.
    /// (3) 같은 requestId 4동시 — 같은 DB 를 보는 서버 두 인스턴스(2+2).
    /// (4) 두 세션 동시 처치 — 보상 합계. 각 줄에 결과를 출력하고 불변식을 고정한다.
    /// </summary>
    [Fact]
    public async Task Concurrency_MeasurementTable()
    {
        // (1) 같은 키 4동시
        using (var fixture = new MvpGameFixture())
        {
            var session = await JoinAsync(fixture, "conc1", "동시하나");
            await SetGoldAsync(fixture, session, 1000);
            var results = await Task.WhenAll(Enumerable.Range(0, 4)
                .Select(_ => fixture.Core.MvpShopBuyAsync(session, new MvpShopBuyRequest(2001, 1, "conc-same"))));

            await using var db = fixture.Db.New();
            var rows = db.EconomyIdempotency.Count(e => e.CharacterId == session.Player!.CharacterId && e.RequestKey == "conc-same");
            var gold = db.Characters.Single(c => c.Id == session.Player!.CharacterId).Gold;
            Console.WriteLine($"[CONC] same-requestId x4 (1 process): success={results.Count(r => r!.Success)}/4 gold={gold} (delta {gold - 1000}) ledger={rows} expected=-10/1");
            Assert.All(results, r => Assert.True(r!.Success));
            Assert.Equal(990, gold);
            Assert.Equal(990, session.Player!.Gold);
            Assert.Equal(1, rows);
        }

        // (2) 다른 키 4동시
        using (var fixture = new MvpGameFixture())
        {
            var session = await JoinAsync(fixture, "conc2", "동시둘");
            await SetGoldAsync(fixture, session, 1000);
            var results = await Task.WhenAll(Enumerable.Range(0, 4)
                .Select(i => fixture.Core.MvpShopBuyAsync(session, new MvpShopBuyRequest(2001, 1, $"conc-diff-{i}"))));

            await using var db = fixture.Db.New();
            var rows = db.EconomyIdempotency.Count(e => e.CharacterId == session.Player!.CharacterId);
            var gold = db.Characters.Single(c => c.Id == session.Player!.CharacterId).Gold;
            Console.WriteLine($"[CONC] different-requestId x4 (1 process): success={results.Count(r => r!.Success)}/4 gold={gold} (delta {gold - 1000}) ledger={rows} expected=-40/4");
            Assert.All(results, r => Assert.True(r!.Success));
            Assert.Equal(960, gold);
            Assert.Equal(4, rows);
        }

        // (3) 같은 키 4동시 — 서버 두 인스턴스가 같은 DB
        using (var fixture = new MvpGameFixture())
        {
            var sessionA = await JoinAsync(fixture, "conc3", "동시셋");
            var characterId = sessionA.Player!.CharacterId;
            await SetGoldAsync(fixture, sessionA, 1000);

            var coreB = new GameCore(fixture.Db.Options, fixture.Options);
            var sessionB = await Flow.LoginAsync(coreB, new FakeTransport(), "conc3");
            var enter = await coreB.EnterWorldAsync(sessionB, new EnterWorldRequest(characterId, 0));
            Assert.True(enter.Success, enter.Message);
            sessionB.Player!.Gold = 1000;
            sessionB.LastPersistedGold = 1000;

            var tasks = new List<Task<MvpTradeResult?>>
            {
                fixture.Core.MvpShopBuyAsync(sessionA, new MvpShopBuyRequest(2001, 1, "conc-cross")),
                fixture.Core.MvpShopBuyAsync(sessionA, new MvpShopBuyRequest(2001, 1, "conc-cross")),
                coreB.MvpShopBuyAsync(sessionB, new MvpShopBuyRequest(2001, 1, "conc-cross")),
                coreB.MvpShopBuyAsync(sessionB, new MvpShopBuyRequest(2001, 1, "conc-cross")),
            };
            var results = await Task.WhenAll(tasks);

            await using var db = fixture.Db.New();
            var rows = db.EconomyIdempotency.Count(e => e.CharacterId == characterId && e.RequestKey == "conc-cross");
            var gold = db.Characters.Single(c => c.Id == characterId).Gold;
            Console.WriteLine($"[CONC] same-requestId x4 (2 processes x2): success={results.Count(r => r!.Success)}/4 gold={gold} (delta {gold - 1000}) ledger={rows} expected=-10/1");
            Assert.All(results, r => Assert.True(r!.Success));
            Assert.Equal(990, gold);
            Assert.Equal(1, rows);
        }

        // (4) 두 세션 동시 처치
        using (var fixture = new MvpGameFixture())
        {
            var sessionA = await JoinAsync(fixture, "conc4", "동시넷");
            await SetGoldAsync(fixture, sessionA, 100);

            var coreB = new GameCore(fixture.Db.Options, fixture.Options);
            var sessionB = await Flow.LoginAsync(coreB, new FakeTransport(), "conc4");
            var enter = await coreB.EnterWorldAsync(sessionB, new EnterWorldRequest(sessionA.Player!.CharacterId, 0));
            Assert.True(enter.Success, enter.Message);

            var monsterA = fixture.Core.World.Entities.Where(e => e.Kind == EntityKind.Monster).OrderBy(e => e.Id).First();
            var monsterB = coreB.World.Entities.Where(e => e.Kind == EntityKind.Monster).OrderBy(e => e.Id).Skip(1).First();
            await Task.WhenAll(
                fixture.Core.RewardMonsterKillAsync(sessionA, monsterA, default),
                coreB.RewardMonsterKillAsync(sessionB, monsterB, default));

            await using var db = fixture.Db.New();
            var gold = db.Characters.Single(c => c.Id == sessionA.Player.CharacterId).Gold;
            var receipts = db.EconomyIdempotency.Count(e => e.Kind == EconomyLedger.KindKillReward);
            Console.WriteLine($"[CONC] two kills (2 processes): gold={gold} (delta {gold - 100}) receipts={receipts} expected=+4/2");
            Assert.Equal(104, gold);
            Assert.Equal(2, receipts);
        }
    }
}
