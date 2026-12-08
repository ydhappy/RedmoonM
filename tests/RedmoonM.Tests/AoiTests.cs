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

        Assert.Single(transport.Frames, f => f.Opcode == Opcode.EntityEnter);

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

    private static WorldSnapshot LastSnapshot(FakeTransport transport)
    {
        var frame = transport.Last(Opcode.WorldSnapshot);
        Assert.True(frame.HasValue, "WorldSnapshot 프레임이 없습니다");
        return WorldSnapshot.Parse(frame!.Value.Body);
    }

    // ---------------------------------------------------------------- 2026-12-09 정적 검수 보완 4건

    /// <summary>
    /// A1: 중복 EnterWorld 가 AoiKnown 을 비우면 같은 엔티티를 다시 EntityEnter 로 보내고
    /// 클라이언트가 경계 엔티티를 재진입시킨다. 재진입은 스냅샷만 보내고 기존 관심 영역을 유지해야 한다.
    /// </summary>
    [Fact]
    public async Task Aoi_DuplicateEnterWorld_KeepsKnownSetAndDoesNotResendEnterDelta()
    {
        using var fixture = new GameFixture(templates: Array.Empty<MonsterTemplate>(), configure: o => o.AoiRadius = 12);
        var transport = new FakeTransport();
        var session = await Flow.JoinAsync(fixture.Core, transport, "aoi09", "중복진입");

        var entersBefore = transport.Count(Opcode.EntityEnter);
        var knownBefore = session.AoiKnown.ToHashSet();
        Assert.NotEmpty(knownBefore);

        var again = await fixture.Core.EnterWorldAsync(session, new EnterWorldRequest(session.Player!.CharacterId, 0));

        Assert.True(again.Success, again.Message);
        Assert.Equal(entersBefore, transport.Count(Opcode.EntityEnter));
        Assert.Equal(knownBefore.OrderBy(x => x), session.AoiKnown.OrderBy(x => x));
        var snapshot = LastSnapshot(transport);
        Assert.Contains(snapshot.Entities, e => e.EntityId == session.Entity!.Id);
        Console.WriteLine($"[AOI-A1] enters before={entersBefore} after={transport.Count(Opcode.EntityEnter)} known={session.AoiKnown.Count}");
    }

    /// <summary>
    /// A3: 상한(32) 경계에서 엔티티가 들락날락하지 않도록, 유지된 수가 하한(28) 아래로 줄 때만
    /// 새 엔티티를 받는다. 경계의 몬스터 하나를 멀리 보내고 더 가까운 몬스터를 넣어도 새 엔티티는 들어오지 않는다.
    /// </summary>
    [Fact]
    public async Task Aoi_SnapshotCap_UsesHysteresisAtTheBoundary()
    {
        using var fixture = new GameFixture(templates: Array.Empty<MonsterTemplate>(), configure: o =>
        {
            o.AoiRadius = 12;
            o.MaxSnapshotEntities = 32;
            o.AoiRefillThreshold = 28;
        });
        var transport = new FakeTransport();
        var session = await Flow.JoinAsync(fixture.Core, transport, "aoi10", "경계몬");

        // 반경 12 안(8×5 격자, 최대 거리 11)에 40마리.
        var monsters = new List<Entity>();
        for (var i = 0; i < 40; i++)
        {
            monsters.Add(SpawnAt(fixture.Core, 1, session.Entity!.X + (i % 8), session.Entity.Y + (i / 8)));
        }

        fixture.Core.SendSnapshotNow(session);
        var first = LastSnapshot(transport);
        Assert.Equal(1 + 32, first.Entities.Count);
        Assert.Equal(33, session.AoiKnown.Count);

        // 경계에 있던 엔티티 하나를 반경 밖으로 보내고, 그보다 가까운 새 엔티티를 들인다.
        var leaving = monsters.First(m => session.AoiKnown.Contains(m.Id));
        leaving.X = session.Entity!.X + 40;
        leaving.Y = session.Entity.Y;
        var newcomer = SpawnAt(fixture.Core, 1, session.Entity.X + 1, session.Entity.Y + 1);

        fixture.Core.SendSnapshotNow(session);
        var second = LastSnapshot(transport);

        // 유지된 수(31)가 하한 28 이상이므로 새 엔티티는 받지 않는다(경계 깜빡임 없음).
        Assert.DoesNotContain(second.Entities, e => e.EntityId == newcomer.Id);
        Assert.Equal(1 + 31, second.Entities.Count);

        // 5마리를 더 내보내 유지 수가 28 아래로 내려가면 그때 새 엔티티가 들어온다.
        var more = monsters.Where(m => m.Id != leaving.Id && session.AoiKnown.Contains(m.Id)).Take(5).ToList();
        foreach (var monster in more)
        {
            monster.X = session.Entity.X + 40;
            monster.Y = session.Entity.Y;
        }

        fixture.Core.SendSnapshotNow(session);
        var third = LastSnapshot(transport);
        Assert.Contains(third.Entities, e => e.EntityId == newcomer.Id);
        // 하한 아래로 내려가면 상한(32)까지 다시 채운다(진입 32 · 재충전 28).
        Assert.Equal(1 + 32, third.Entities.Count);
        Assert.Equal(third.Entities.Count, session.AoiKnown.Count);

        Console.WriteLine($"[AOI-A3] first={first.Entities.Count} second={second.Entities.Count} third={third.Entities.Count} cap=32 refill=28");
    }

    /// <summary>
    /// A4: 이탈 델타(엔티티 id 목록)가 전체 스냅샷 본문보다 커지면 델타를 생략하고 스냅샷만 보낸다.
    /// 스냅샷은 매번 전체 목록이므로 클라이언트가 보는 상태는 같다.
    /// </summary>
    [Fact]
    public async Task Aoi_LargeLeaveDelta_FallsBackToTheFullSnapshot()
    {
        using var fixture = new GameFixture(templates: Array.Empty<MonsterTemplate>(), configure: o => o.AoiRadius = 12);
        var transport = new FakeTransport();
        var session = await Flow.JoinAsync(fixture.Core, transport, "aoi11", "폴백");

        var monsters = new List<Entity>();
        for (var i = 0; i < 32; i++)
        {
            monsters.Add(SpawnAt(fixture.Core, 1, session.Entity!.X + (i % 8), session.Entity.Y + (i / 8)));
        }

        fixture.Core.SendSnapshotNow(session);
        var skippedBefore = fixture.Core.Metrics.TotalAoiDeltaSkipped;
        var leavesBefore = transport.Count(Opcode.EntityLeave);

        // 32마리가 한 번에 반경 밖으로 사라진다 → 이탈 델타(2+32×4=130B) > 스냅샷 본문.
        foreach (var monster in monsters)
        {
            monster.X = session.Entity!.X + 40;
            monster.Y = session.Entity.Y;
        }

        fixture.Core.SendSnapshotNow(session);
        var snapshot = LastSnapshot(transport);

        Assert.Single(snapshot.Entities);                       // 자기 자신만
        Assert.Equal(leavesBefore, transport.Count(Opcode.EntityLeave));
        Assert.True(fixture.Core.Metrics.TotalAoiDeltaSkipped > skippedBefore,
            "이탈 델타가 스냅샷보다 큰 경우는 폴백으로 집계되어야 합니다");
        Assert.Single(session.AoiKnown);

        Console.WriteLine($"[AOI-A4] leaveDelta=130B snapshot={snapshot.Encode().Length}B skipped={fixture.Core.Metrics.TotalAoiDeltaSkipped}");
    }

    /// <summary>
    /// A2: 세션 락이 없으면 AoiKnown(HashSet)과 PendingEvents 를 여러 스레드가 동시에 만져
    /// 예외·불일치가 생긴다. 네 스레드가 같은 세션 스냅샷을 200회씩 만들어도 상태가 깨지지 않아야 한다.
    /// </summary>
    [Fact]
    public async Task Aoi_ConcurrentSnapshots_DoNotCorruptSessionState()
    {
        using var fixture = new GameFixture(templates: Array.Empty<MonsterTemplate>(), configure: o => o.AoiRadius = 12);
        var transport = new FakeTransport();
        var session = await Flow.JoinAsync(fixture.Core, transport, "aoi12", "동시스냅");
        for (var i = 0; i < 20; i++)
        {
            SpawnAt(fixture.Core, 1, session.Entity!.X + (i % 6), session.Entity.Y + (i / 6));
        }

        var errors = new System.Collections.Concurrent.ConcurrentBag<string>();
        var tasks = Enumerable.Range(0, 4).Select(_ => Task.Run(() =>
        {
            for (var i = 0; i < 200; i++)
            {
                try
                {
                    fixture.Core.SendSnapshotNow(session);
                    // AoiKnown 은 세션 락 안에서만 읽는다(밖에서 Clear~UnionWith 사이를 보면 0 이 보일 수 있다).
                    int count;
                    lock (session.AoiGate)
                    {
                        count = session.AoiKnown.Count;
                    }

                    if (count < 1 || count > 1 + fixture.Options.MaxSnapshotEntities)
                    {
                        errors.Add($"AoiKnown 크기 이상: {count}");
                    }
                }
                catch (Exception ex)
                {
                    errors.Add(ex.GetType().Name + ": " + ex.Message);
                }
            }
        })).ToArray();

        await Task.WhenAll(tasks);

        Assert.Empty(errors);
        var snapshot = LastSnapshot(transport);
        lock (session.AoiGate)
        {
            Assert.InRange(session.AoiKnown.Count, 1, 1 + fixture.Options.MaxSnapshotEntities);
            Assert.Equal(snapshot.Entities.Count, session.AoiKnown.Count);
        }
        Console.WriteLine($"[AOI-A2] 800 snapshots, errors=0, known={session.AoiKnown.Count}");
    }

    /// <summary>
    /// 실맵(256×192 대륙) 기준 AOI 절감률 실측. 16×9 플라자에서는 반경 12가 거의 전 영역이라
    /// 10% 였지만, 대륙에서는 스냅샷이 국소로 줄어든다(합성 인구 1,000마리 + 실제 시드 인구 두 경우).
    /// </summary>
    [Fact]
    public async Task Aoi_RealContinent256x192_ReportsSnapshotSavings()
    {
        using var fixture = new MvpGameFixture();
        var world = fixture.Catalog.World!;
        Assert.Equal(256, world.Width);
        Assert.Equal(192, world.Height);

        var session = await Flow.LoginAsync(fixture.Core, new FakeTransport(), "aoi16");
        var list = await fixture.Core.CreateCharacterAsync(session, new CreateCharacterRequest("대륙관심", 0));
        var character = list.Characters.Single(c => c.Name == "대륙관심");
        var enter = await fixture.Core.EnterWorldAsync(session, new EnterWorldRequest(character.Id, 0));
        Assert.True(enter.Success, enter.Message);

        // 상한(32)은 두 경우 모두에 걸리므로, 절감률을 재려면 상한을 풀고 비교한다.
        fixture.Options.MaxSnapshotEntities = 1000;
        fixture.Options.AoiRefillThreshold = 0;

        // (a) 실제 시드 인구(시작 마을 10마리 + NPC 3) — 플레이어가 마을에 있을 때
        var seededAoi = fixture.Core.BuildSnapshotWithRadius(session, ServerMetrics.NowMs(), fixture.Options.AoiRadius);
        var seededFull = fixture.Core.BuildSnapshotWithRadius(session, ServerMetrics.NowMs(), 400);
        Console.WriteLine($"[AOI-REAL] seed population: aoi entities={seededAoi.Entities.Count} bytes={seededAoi.Encode().Length} " +
                          $"full entities={seededFull.Entities.Count} bytes={seededFull.Encode().Length}");

        // (b) 대륙 전역에 고르게 1,000마리(8×5 간격) — AOI 가 국소로 줄어드는 정도를 잰다.
        var template = fixture.Core.World.Template(5001)!;
        var spawned = 0;
        for (var y = 4; y < world.Height && spawned < 1000; y += 8)
        {
            for (var x = 4; x < world.Width && spawned < 1000; x += 5)
            {
                fixture.Core.World.SpawnMonster(template, x, y);
                spawned++;
            }
        }

        var aoi = fixture.Core.BuildSnapshotWithRadius(session, ServerMetrics.NowMs(), fixture.Options.AoiRadius);
        var full = fixture.Core.BuildSnapshotWithRadius(session, ServerMetrics.NowMs(), 400);
        var aoiBytes = aoi.Encode().Length;
        var fullBytes = full.Encode().Length;
        var saving = 100.0 * (1 - (double)aoiBytes / fullBytes);
        Console.WriteLine($"[AOI-REAL] synthetic population {spawned}: aoi entities={aoi.Entities.Count} bytes={aoiBytes} " +
                          $"full entities={full.Entities.Count} bytes={fullBytes} saving={saving:0.0}%");

        Assert.True(aoi.Entities.Count < full.Entities.Count / 10, "AOI 는 전 영역의 1/10 미만이어야 합니다");
        Assert.True(aoiBytes * 5 < fullBytes, $"AOI {aoiBytes}B 가 전체 {fullBytes}B 의 20% 미만이어야 합니다");
    }
}
