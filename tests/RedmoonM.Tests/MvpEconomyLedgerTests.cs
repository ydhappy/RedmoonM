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

        Assert.Equal(1000 - 60, session.Player.Gold);       // 30 × 2 = 60, 한 번만 차감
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
        Assert.Equal(1000 - 60, session.Player.Gold);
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
        Assert.Equal(goldBefore + 11, session.Player.Gold);   // 30 × 0.35 = 10.5 → 11, 한 번만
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

        // 같은 캐릭터에 서로 다른 키 5건을 동시에 보낸다(30 × 5 = 150).
        var tasks = Enumerable.Range(0, 5)
            .Select(i => fixture.Core.MvpShopBuyAsync(session, new MvpShopBuyRequest(2001, 1, $"concurrent-{i}")))
            .ToList();
        var results = await Task.WhenAll(tasks);

        Assert.All(results, r => Assert.True(r!.Success));
        Assert.Equal(10_000 - 150, session.Player.Gold);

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
        Assert.Equal(1000 - 30, session.Player.Gold);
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
        Assert.Equal(20, reward.Exp);   // 첫 처리 결과를 그대로 돌려준다
    }
}
