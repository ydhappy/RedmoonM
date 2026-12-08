using System.Linq;
using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using RedmoonM.Server;
using RedmoonM.Server.World;
using Xunit;

namespace RedmoonM.Tests;

/// <summary>
/// AOI(관심 영역) — 표준 SV-05. 관심 반경 밖 엔티티 제외, 진입/이탈 델타 1회, 파티원 축약,
/// 그리고 방송 바이트 감소를 수치로 고정한다.
/// </summary>
public class AoiTests
{
    private static readonly MonsterTemplate Dummy = new(1, "관심몹", 1, 30, 5, 0, 20, 15, "moon_shard", 0.0, 1, 60, 4, 2.5);

    private static Entity SpawnAt(GameCore core, int templateId, int x, int y)
    {
        var monster = core.World.SpawnMonster(Dummy, x, y);
        monster.Hp = monster.MaxHp;
        return monster;
    }

    [Fact]
    public async Task Aoi_EntityThirtyTilesAway_IsExcludedFromSnapshot()
    {
        using var fixture = new GameFixture(templates: Array.Empty<MonsterTemplate>(), configure: o => o.AoiRadius = 12);
        var session = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "aoi01", "관심하나");

        var far = SpawnAt(fixture.Core, 1, session.Entity!.X + 30, session.Entity.Y);
        var near = SpawnAt(fixture.Core, 1, session.Entity.X + 5, session.Entity.Y);

        var snapshot = fixture.Core.BuildSnapshot(session, ServerMetrics.NowMs());

        Assert.Equal(session.Entity.Id, snapshot.Entities[0].EntityId);
        Assert.Contains(snapshot.Entities, e => e.EntityId == near.Id);
        Assert.DoesNotContain(snapshot.Entities, e => e.EntityId == far.Id);
    }

    [Fact]
    public async Task Aoi_SnapshotRespectsConfiguredRadius()
    {
        using var fixture = new GameFixture(templates: Array.Empty<MonsterTemplate>(), configure: o => o.AoiRadius = 5);
        var session = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "aoi02", "관심둘");

        var atSix = SpawnAt(fixture.Core, 1, session.Entity!.X + 6, session.Entity.Y);
        var atFive = SpawnAt(fixture.Core, 1, session.Entity.X + 5, session.Entity.Y);

        var snapshot = fixture.Core.BuildSnapshot(session, ServerMetrics.NowMs());

        Assert.Contains(snapshot.Entities, e => e.EntityId == atFive.Id);
        Assert.DoesNotContain(snapshot.Entities, e => e.EntityId == atSix.Id);
        Assert.Equal(5, fixture.Options.AoiRadius);
    }

    [Fact]
    public async Task Aoi_EntityEnter_Once_WhenEnteringRadius_And_EntityLeave_Once_WhenLeaving()
    {
        using var fixture = new GameFixture(templates: Array.Empty<MonsterTemplate>(), configure: o => o.AoiRadius = 12);
        var transport = new FakeTransport();
        var session = await Flow.JoinAsync(fixture.Core, transport, "aoi03", "관심셋");

        // 입장 직후: 관심 영역 안의 모든 엔티티가 한 번에 EntityEnter 로 온다.
        var firstEnter = transport.Frames.Where(f => f.Opcode == Opcode.EntityEnter).ToList();
        Assert.Single(firstEnter);
        Assert.Contains(EntityEnter.Parse(firstEnter[0].Body).Entities, e => e.EntityId == session.Entity!.Id);

        // 반경 밖(30타일)에 몬스터를 두고 틱을 돌려도 Enter 는 늘지 않는다.
        var monster = SpawnAt(fixture.Core, 1, session.Entity!.X + 30, session.Entity.Y);
        for (var i = 0; i < 4; i++)
        {
            fixture.Core.Tick(ServerMetrics.NowMs() + i);
        }

        Assert.Single(transport.Frames.Where(f => f.Opcode == Opcode.EntityEnter));

        // 접근시키면 EntityEnter 1회.
        monster.X = session.Entity.X + 2;
        monster.Y = session.Entity.Y;
        fixture.Core.Tick(ServerMetrics.NowMs() + 100);
        fixture.Core.Tick(ServerMetrics.NowMs() + 200);

        var enters = transport.Frames.Where(f => f.Opcode == Opcode.EntityEnter).ToList();
        Assert.Equal(2, enters.Count);
        var entered = EntityEnter.Parse(enters[^1].Body).Entities;
        Assert.Single(entered);
        Assert.Equal(monster.Id, entered[0].EntityId);

        // 다시 멀어지면 EntityLeave 1회.
        monster.X = session.Entity.X + 30;
        monster.Y = session.Entity.Y;
        fixture.Core.Tick(ServerMetrics.NowMs() + 300);
        fixture.Core.Tick(ServerMetrics.NowMs() + 400);

        var leaves = transport.Frames.Where(f => f.Opcode == Opcode.EntityLeave).ToList();
        Assert.Single(leaves);
        Assert.Equal(new[] { monster.Id }, EntityLeave.Parse(leaves[0].Body).EntityIds);
    }

    [Fact]
    public async Task Aoi_PartyMemberOutsideRadius_IsIncludedAsShadow()
    {
        using var fixture = new GameFixture(templates: Array.Empty<MonsterTemplate>(), configure: o => o.AoiRadius = 12);
        var leader = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "aoi04", "파티장");
        var member = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "aoi05", "파티원");

        fixture.Core.PartyCreate(leader);
        fixture.Core.PartyInvite(leader, new PartyInviteRequest(member.Player!.Name));
        fixture.Core.PartyRespond(member, new PartyRespondRequest(true));
        Assert.NotNull(leader.Party);
        Assert.Equal(2, leader.Party!.Members.Count);

        member.Entity!.X = leader.Entity!.X + 40;
        member.Entity.Y = leader.Entity.Y;

        var snapshot = fixture.Core.BuildSnapshot(leader, ServerMetrics.NowMs());
        var shadow = snapshot.Entities.SingleOrDefault(e => e.EntityId == member.Entity.Id);

        Assert.NotNull(shadow);
        Assert.Equal(GameCore.PartyShadowKind, shadow!.Kind);
        Assert.Equal(member.Entity.X, shadow.X);
        Assert.Equal(member.Entity.Y, shadow.Y);
        Assert.Equal(0, shadow.Hp);        // 축약: 좌표만
        Assert.Equal(0, shadow.Level);
    }

    [Fact]
    public async Task Aoi_PartyShadow_CanBeDisabled()
    {
        using var fixture = new GameFixture(templates: Array.Empty<MonsterTemplate>(), configure: o =>
        {
            o.AoiRadius = 12;
            o.AoiPartyAlways = false;
        });
        var leader = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "aoi06", "파티장둘");
        var member = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "aoi07", "파티원둘");

        fixture.Core.PartyCreate(leader);
        fixture.Core.PartyInvite(leader, new PartyInviteRequest(member.Player!.Name));
        fixture.Core.PartyRespond(member, new PartyRespondRequest(true));

        member.Entity!.X = leader.Entity!.X + 40;
        member.Entity.Y = leader.Entity.Y;

        var snapshot = fixture.Core.BuildSnapshot(leader, ServerMetrics.NowMs());
        Assert.DoesNotContain(snapshot.Entities, e => e.EntityId == member.Entity.Id);
    }

    [Fact]
    public async Task Aoi_SnapshotBytes_Shrink_ComparedToFullWorld()
    {
        using var fixture = new GameFixture(templates: Array.Empty<MonsterTemplate>());
        var session = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "aoi08", "관심여덟");

        // 반경 안 3마리, 반경 밖(20~28타일) 20마리.
        for (var i = 0; i < 3; i++)
        {
            SpawnAt(fixture.Core, 1, session.Entity!.X + 1 + i, session.Entity.Y);
        }

        for (var i = 0; i < 20; i++)
        {
            SpawnAt(fixture.Core, 1, session.Entity!.X + 20 + i, session.Entity.Y + 1);
        }

        var aoi = fixture.Core.BuildSnapshotWithRadius(session, ServerMetrics.NowMs(), fixture.Options.AoiRadius);
        var full = fixture.Core.BuildSnapshotWithRadius(session, ServerMetrics.NowMs(), 200);

        var aoiBytes = aoi.Encode().Length;
        var fullBytes = full.Encode().Length;

        Assert.Equal(4, aoi.Entities.Count);           // 자기 + 3
        Assert.Equal(24, full.Entities.Count);         // 자기 + 23
        Assert.True(aoiBytes < fullBytes, $"AOI {aoiBytes}B 가 전체 {fullBytes}B 보다 작아야 합니다");
        Assert.True(aoiBytes < fullBytes * 0.5, $"AOI {aoiBytes}B 가 전체 {fullBytes}B 의 절반 미만이어야 합니다");

        // 보고용 수치를 남긴다.
        Console.WriteLine($"[AOI] entities aoi={aoi.Entities.Count} full={full.Entities.Count} bytes aoi={aoiBytes} full={fullBytes} ratio={(double)aoiBytes / fullBytes:0.00}");
    }
}
