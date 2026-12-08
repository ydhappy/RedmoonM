using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using RedmoonM.Server.World;

namespace RedmoonM.Server;

/// <summary>
/// AOI(관심 영역) — 표준 SV-05. 스냅샷은 반경 <see cref="ServerOptions.AoiRadius"/> 안의 엔티티만 싣고,
/// 세션별로 새로 들어온 엔티티는 <c>EntityEnter</c>, 빠진 엔티티는 <c>EntityLeave</c> 로 알린다.
/// 자기 자신은 항상 포함하고, 파티원은 반경 밖이어도 좌표만 축약해(Kind = 3) 포함한다.
/// </summary>
public sealed partial class GameCore
{
    /// <summary>축약된 파티원 스냅샷의 Kind 값(좌표·이름만 유효, HP/레벨은 0).</summary>
    public const byte PartyShadowKind = 3;

    /// <summary>관심 영역 안의 엔티티 스냅샷 목록(자기 자신이 첫 번째).</summary>
    private List<EntitySnapshot> CollectAoi(GameSession session, int radius)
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
            foreach (var (_, snapshot) in nearby.Take(Math.Max(0, _options.MaxSnapshotEntities)))
            {
                list.Add(snapshot);
            }
        }

        return list;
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
    public WorldSnapshot BuildSnapshotWithRadius(GameSession session, long nowMs, int radius) =>
        BuildSnapshot(session, nowMs, CollectAoi(session, radius));

    /// <summary>
    /// AOI 델타 + 스냅샷 전송. 진입·이탈이 없으면 델타 패킷을 보내지 않는다.
    /// </summary>
    private void SendSnapshot(GameSession session, long nowMs)
    {
        var entities = CollectAoi(session, _options.AoiRadius);
        var current = new HashSet<int>(entities.Select(e => e.EntityId));

        var enter = entities.Where(e => !session.AoiKnown.Contains(e.EntityId)).ToList();
        var leave = session.AoiKnown.Where(id => !current.Contains(id)).ToList();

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

        var snapshot = BuildSnapshot(session, nowMs, entities);
        var body = snapshot.Encode();
        Send(session, Opcode.WorldSnapshot, body);
        Metrics.SnapshotSent();
        Metrics.AoiSnapshotBytes(snapshot.Entities.Count, body.Length);
    }
}
