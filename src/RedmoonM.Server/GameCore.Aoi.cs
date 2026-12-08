using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using RedmoonM.Server.World;

namespace RedmoonM.Server;

/// <summary>
/// AOI(관심 영역) — 표준 SV-05. 스냅샷은 반경 <see cref="ServerOptions.AoiRadius"/> 안의 엔티티만 싣고,
/// 세션별로 새로 들어온 엔티티는 <c>EntityEnter</c>, 빠진 엔티티는 <c>EntityLeave</c> 로 알린다.
/// 자기 자신은 항상 포함하고, 파티원은 반경 밖이어도 좌표만 축약해(Kind = 3) 포함한다.
/// </summary>
/// <remarks>
/// 2026-12-09 보완(정적 검수 지적 4건):
/// <list type="number">
/// <item>중복 <c>EnterWorld</c> 가 <c>AoiKnown</c> 을 비워 전체 목록을 다시 보내던 문제 — 세션 상태를
/// 비우지 않고 현재 관심 영역과의 차이만 계산한다(스냅샷은 세션 단위로 매번 재구성된다).</item>
/// <item>세션별 락 부재 — <see cref="GameSession.AoiGate"/> 로 스냅샷 생성·관심영역 갱신·전송을 직렬화한다.</item>
/// <item>상한(<see cref="ServerOptions.MaxSnapshotEntities"/>) 하드 컷의 경계 깜빡임 —
/// <see cref="ServerOptions.AoiRefillThreshold"/> 하한 워터마크로 히스테리시스를 둔다.</item>
/// <item>델타(진입+이탈) 페이로드가 전체 스냅샷보다 큰 경우 — 델타를 생략하고 전체 스냅샷으로 폴백한다
/// (스냅샷은 매번 전체 목록이므로 클라이언트 상태는 같다).</item>
/// </list>
/// </remarks>
public sealed partial class GameCore
{
    /// <summary>축약된 파티원 스냅샷의 Kind 값(좌표·이름만 유효, HP/레벨은 0).</summary>
    public const byte PartyShadowKind = 3;

    /// <summary>
    /// 관심 영역 안의 엔티티 스냅샷 목록(자기 자신이 첫 번째).
    /// <paramref name="known"/> 은 직전 스냅샷의 엔티티 id 집합이며, 상한 히스테리시스(유지 우선)에 쓴다.
    /// null 이면 히스테리시스 없이 상한만 적용한다(계측·테스트용).
    /// </summary>
    private List<EntitySnapshot> CollectAoi(GameSession session, int radius, IReadOnlySet<int>? known = null)
    {
        var self = session.Entity!;
        var list = new List<EntitySnapshot>
        {
            new(self.Id, self.Kind, self.Name, self.X, self.Y, self.Hp, self.MaxHp, self.Level),
        };

        lock (_worldGate)
        {
            var partyMembers = session.Party?.Members.ToHashSet() ?? new HashSet<long>();
            var nearby = new List<(int Distance, EntitySnapshot Snapshot)>();

            foreach (var other in World.Entities)
            {
                if (other.Id == self.Id || other.MapId != self.MapId)
                {
                    continue;
                }

                var distance = Math.Abs(other.X - self.X) + Math.Abs(other.Y - self.Y);
                if (distance <= radius)
                {
                    nearby.Add((distance, new EntitySnapshot(other.Id, other.Kind, other.Name, other.X, other.Y,
                        other.Hp, other.MaxHp, other.Level)));
                    continue;
                }

                // 파티원은 반경 밖이어도 좌표만 축약해 넣는다(옵션).
                if (_options.AoiPartyAlways && other.Kind == EntityKind.Player && other.CharacterId is { } characterId
                    && partyMembers.Contains(characterId))
                {
                    nearby.Add((distance, new EntitySnapshot(other.Id, PartyShadowKind, other.Name, other.X, other.Y, 0, 0, 0)));
                }
            }

            nearby.Sort((a, b) => a.Distance != b.Distance ? a.Distance.CompareTo(b.Distance) : a.Snapshot.EntityId.CompareTo(b.Snapshot.EntityId));

            list.AddRange(SelectWithHysteresis(nearby, known));
        }

        return list;
    }

    /// <summary>
    /// 상한 히스테리시스(SV-05). 이미 실린 엔티티를 가까운 순으로 <see cref="ServerOptions.MaxSnapshotEntities"/>
    /// 까지 유지하고, 그 수가 <see cref="ServerOptions.AoiRefillThreshold"/> 아래로 줄었을 때만 새 엔티티를 받는다.
    /// 상한 경계에서 엔티티가 들락날락(깜빡임)하지 않게 하는 장치다.
    /// </summary>
    private List<EntitySnapshot> SelectWithHysteresis(List<(int Distance, EntitySnapshot Snapshot)> sorted,
        IReadOnlySet<int>? known)
    {
        var cap = Math.Max(0, _options.MaxSnapshotEntities);
        if (cap == 0)
        {
            return new List<EntitySnapshot>();
        }

        // 히스테리시스 없음(하한 0 이하 또는 알려진 집합 없음): 단순 상한.
        var refill = Math.Clamp(_options.AoiRefillThreshold, 0, cap);
        if (known is null || known.Count == 0 || refill == 0)
        {
            return sorted.Take(cap).Select(e => e.Snapshot).ToList();
        }

        var selected = new HashSet<int>(cap);
        foreach (var (_, snapshot) in sorted)
        {
            if (selected.Count >= cap)
            {
                break;
            }

            if (known.Contains(snapshot.EntityId))
            {
                selected.Add(snapshot.EntityId);
            }
        }

        // 유지된 수가 하한 아래일 때만 새 엔티티로 채운다(경계 깜빡임 방지).
        if (selected.Count < refill)
        {
            foreach (var (_, snapshot) in sorted)
            {
                if (selected.Count >= cap)
                {
                    break;
                }

                selected.Add(snapshot.EntityId);
            }
        }

        return sorted.Where(e => selected.Contains(e.Snapshot.EntityId)).Select(e => e.Snapshot).ToList();
    }

    /// <summary>스냅샷 본문(엔티티 목록을 이미 계산한 경우).</summary>
    private WorldSnapshot BuildSnapshot(GameSession session, long nowMs, List<EntitySnapshot> entities)
    {
        lock (_worldGate)
        {
            var entity = session.Entity!;
            var player = session.Player!;

            var events = session.PendingEvents.Count > 8
                ? session.PendingEvents.GetRange(session.PendingEvents.Count - 8, 8)
                : session.PendingEvents.ToList();
            session.PendingEvents.Clear();

            var online = _byAccount.Values.Count(s => s.InWorld && s.Player?.Channel == player.Channel);

            return new WorldSnapshot(_tickCounter, nowMs, entity.Id, entity.Hp, player.MaxHp,
                player.Mp, player.MaxMp, player.Exp, player.Level, player.Gold, entity.X, entity.Y,
                player.MapId, player.Channel, online, entities, events);
        }
    }

    /// <summary>테스트·계측용: 지정한 반경으로 스냅샷을 만든다(세션 상태는 바꾸지 않는다).</summary>
    public WorldSnapshot BuildSnapshotWithRadius(GameSession session, long nowMs, int radius)
    {
        lock (session.AoiGate)
        {
            return BuildSnapshot(session, nowMs, CollectAoi(session, radius, session.AoiKnown));
        }
    }

    /// <summary>테스트·계측용: 틱을 기다리지 않고 AOI 스냅샷·델타를 지금 계산해 보낸다.</summary>
    public void SendSnapshotNow(GameSession session, long? nowMs = null) =>
        SendSnapshot(session, nowMs ?? ServerMetrics.NowMs());

    /// <summary>
    /// AOI 델타 + 스냅샷 전송. 진입·이탈이 없으면 델타 패킷을 보내지 않는다.
    /// 델타 본문이 전체 스냅샷 본문보다 크면 델타를 생략하고 스냅샷만 보낸다(A4).
    /// </summary>
    private void SendSnapshot(GameSession session, long nowMs)
    {
        // A2: 세션 단위 직렬화. 틱 루프 / 입장 / 맵이동이 같은 세션의 AoiKnown·PendingEvents 를
        // 동시에 만들지 못하게 한다(재진입 lock 은 Monitor 재귀라 안전하다).
        lock (session.AoiGate)
        {
            var entities = CollectAoi(session, _options.AoiRadius, session.AoiKnown);
            var current = new HashSet<int>(entities.Select(e => e.EntityId));

            var enter = entities.Where(e => !session.AoiKnown.Contains(e.EntityId)).ToList();
            var leave = session.AoiKnown.Where(id => !current.Contains(id)).ToList();

            var snapshot = BuildSnapshot(session, nowMs, entities);
            var body = snapshot.Encode();

            // A4: 델타(진입 엔티티 + 이탈 id) 본문이 전체 스냅샷 본문보다 크면 델타를 버린다.
            //     스냅샷은 매번 전체 목록이므로 클라이언트는 델타 없이도 같은 상태가 된다.
            var deltaBytes = (enter.Count == 0 ? 0 : new EntityEnter(enter).Encode().Length)
                             + (leave.Count == 0 ? 0 : new EntityLeave(leave).Encode().Length);
            var deltaSkipped = deltaBytes > body.Length;
            if (deltaSkipped)
            {
                enter.Clear();
                leave.Clear();
                Metrics.AoiDeltaSkipped();
            }

            // 관심 영역 집합은 이번 스냅샷 기준으로 교체한다(비우지 않고 교체).
            session.AoiKnown.Clear();
            session.AoiKnown.UnionWith(current);

            if (enter.Count > 0)
            {
                Send(session, Opcode.EntityEnter, new EntityEnter(enter).Encode());
                Metrics.AoiEntered(enter.Count);
            }

            if (leave.Count > 0)
            {
                Send(session, Opcode.EntityLeave, new EntityLeave(leave).Encode());
                Metrics.AoiLeft(leave.Count);
            }

            Send(session, Opcode.WorldSnapshot, body);
            Metrics.SnapshotSent();
            Metrics.AoiSnapshotBytes(snapshot.Entities.Count, body.Length);
        }
    }
}
