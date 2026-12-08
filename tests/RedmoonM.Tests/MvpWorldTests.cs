using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using RedmoonM.Server;
using RedmoonM.Server.Mvp;
using RedmoonM.Server.Seeding;
using RedmoonM.Server.World;
using Xunit;

namespace RedmoonM.Tests;

/// <summary>
/// C1 — seed-mvp <c>world.json</c>(256×192 대륙)을 실제 게임 월드가 소비하는지 고정한다:
/// 지형 걷기 판정, 지역 판정, 포털 8개로 인한 지역 전환, 마을 스폰 좌표.
/// </summary>
public class MvpWorldTests
{
    private static async Task<GameSession> JoinAsync(MvpGameFixture fixture, FakeTransport transport, string account, string name)
    {
        var session = await Flow.LoginAsync(fixture.Core, transport, account);
        var list = await fixture.Core.CreateCharacterAsync(session, new CreateCharacterRequest(name, 0));
        var character = list.Characters.Single(c => c.Name == name);
        var enter = await fixture.Core.EnterWorldAsync(session, new EnterWorldRequest(character.Id, 0));
        Assert.True(enter.Success, enter.Message);
        return session;
    }

    [Fact]
    public void World_LoadsTerrainRegionsPortalsAndSpawnsFromTheSeed()
    {
        using var fixture = new MvpGameFixture();
        var world = fixture.Catalog.World;
        Assert.NotNull(world);

        Assert.Equal(256, world!.Width);
        Assert.Equal(192, world.Height);
        Assert.Equal(32, world.TileSize);
        Assert.Equal(11, world.Regions.Count);
        Assert.Equal(8, world.Portals.Count);
        Assert.Equal(4, world.Def.Spawns.Count);

        // 지형: 모래·풀·숲·길·유적·다리는 걷고, 바다·강·산·절벽·성벽은 막힌다.
        Assert.True(world.IsWalkable(128, 140));
        Assert.False(world.IsWalkable(20, 95));      // 긴강(강)
        Assert.False(world.IsWalkable(230, 100));    // 동쪽 바다
        Assert.True(world.IsWalkable(110, 95));      // 긴강 위 다리(110,95)는 걷는다

        // 지역 판정
        Assert.Equal("dawn_plaza", world.RegionAt(128, 140)!.Id);
        Assert.Equal("river_village", world.RegionAt(58, 96)!.Id);
        Assert.Equal("ironhold", world.RegionAt(140, 42)!.Id);

        // 게임 월드가 같은 격자를 쓴다(맵 정의 = 대륙).
        Assert.Equal(256, fixture.Core.World.Map.Width);
        Assert.Equal(192, fixture.Core.World.Map.Height);
        Assert.NotNull(fixture.Core.World.Terrain);
    }

    [Fact]
    public async Task Movement_RefusesCrossingTheRiverOutsideABridge()
    {
        using var fixture = new MvpGameFixture();
        var session = await JoinAsync(fixture, new FakeTransport(), "world01", "강막힘");
        session.Entity!.X = 20;
        session.Entity.Y = 91;

        var accepted = fixture.Core.ValidateMove(session, new MoveRequest(20, 96, 1));

        Assert.Null(accepted);
        Assert.Equal(20, session.Entity.X);
        Assert.Equal(91, session.Entity.Y);
    }

    [Fact]
    public async Task Movement_CrossesTheRiverOnABridge()
    {
        using var fixture = new MvpGameFixture();
        var session = await JoinAsync(fixture, new FakeTransport(), "world02", "다리건넘");
        session.Entity!.X = 110;
        session.Entity.Y = 91;

        var accepted = fixture.Core.ValidateMove(session, new MoveRequest(110, 97, 1));

        Assert.NotNull(accepted);
        Assert.Equal(110, session.Entity.X);
        Assert.Equal(97, session.Entity.Y);
    }

    [Fact]
    public async Task Movement_OntoAPortalTile_ChangesRegionAndSendsMapChange()
    {
        using var fixture = new MvpGameFixture();
        var transport = new FakeTransport();
        var session = await JoinAsync(fixture, transport, "world03", "포털손");
        var world = fixture.Catalog.World!;

        // p01: 새벽 광장 (110,150) → 물소리 마을 (58,96)
        var portal = world.Portals.Single(p => p.Id == "p01");
        session.Entity!.X = portal.FromX + 1;
        session.Entity.Y = portal.FromY;

        var accepted = fixture.Core.ValidateMove(session, new MoveRequest(portal.FromX, portal.FromY, 1));

        Assert.NotNull(accepted);
        Assert.Equal(portal.ToX, session.Entity.X);
        Assert.Equal(portal.ToY, session.Entity.Y);
        Assert.Equal(portal.ToMap, fixture.Core.World.RegionIdAt(session.Entity.X, session.Entity.Y));
        Assert.Equal(portal.ToX, session.Player!.X);
        Assert.Equal(portal.ToY, session.Player.Y);

        var change = transport.Last(Opcode.MapChangeResult);
        Assert.True(change.HasValue, "포털 전환은 MapChangeResult 로 알려야 합니다");
        var result = MapChangeResult.Parse(change!.Value.Body);
        Assert.True(result.Success);
        Assert.Equal("물소리 마을", result.MapName);
        Assert.Equal(portal.ToX, result.X);
        Assert.Equal(portal.ToY, result.Y);
    }

    [Fact]
    public async Task KillRewards_UseExpBaseAndMonsterGrade()
    {
        using var fixture = new MvpGameFixture();
        var session = await JoinAsync(fixture, new FakeTransport(), "world04", "등급손");

        var normal = fixture.Core.World.Entities.First(e => e.Kind == EntityKind.Monster && e.TemplateId == 5003);
        var elite = fixture.Core.World.Entities.First(e => e.Kind == EntityKind.Monster && e.TemplateId == 5002);
        var normalApplied = await fixture.Core.RewardMonsterKillAsync(session, normal, default);
        var eliteApplied = await fixture.Core.RewardMonsterKillAsync(session, elite, default);

        Assert.Equal(8, normalApplied.Exp);    // 5003 풀슬라임 · expBase 8 · 보통 ×1.0
        Assert.Equal(56, eliteApplied.Exp);    // 5002 해골 병사 · expBase 31 · 정예 ×1.8 = 55.8 → 56
        // 8 + 56 = 64 ≥ L1 요구 경험치(60) → L2 로 오르고 남은 경험치가 된다.
        Assert.Equal(2, session.Player!.Level);
        Assert.Equal(8 + 56 - MvpFormulas.ExpToNext(1), session.Player.Exp);
    }
}
