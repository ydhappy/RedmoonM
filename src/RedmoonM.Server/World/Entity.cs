namespace RedmoonM.Server.World;

public static class EntityKind
{
    public const byte Player = 0;
    public const byte Monster = 1;

    /// <summary>MVP 슬라이스: map-plaza.json 의 NPC. 움직이지 않고 공격 대상이 아니다.</summary>
    public const byte Npc = 2;
}

/// <summary>A live thing on the map: a player or a spawned monster.</summary>
public sealed class Entity
{
    public int Id { get; init; }
    public byte Kind { get; init; }
    public string Name { get; set; } = string.Empty;
    public int X { get; set; }
    public int Y { get; set; }
    public int Hp { get; set; }
    public int MaxHp { get; set; }
    public int Mp { get; set; }
    public int MaxMp { get; set; }
    public int Level { get; set; } = 1;
    public int Attack { get; set; }
    public int Defense { get; set; }

    /// <summary>Monster only: 마법 방어(seed-mvp mdef). 플레이어는 0.</summary>
    public int MagicDefense { get; set; }

    /// <summary>Monster only: 이동 속도 배율(seed-mvp speed).</summary>
    public double MoveSpeed { get; set; } = 1.0;

    /// <summary>NPC only: seed-mvp NPC id (7001~).</summary>
    public int NpcId { get; init; }

    /// <summary>Player only.</summary>
    public long? CharacterId { get; init; }

    public long? AccountId { get; init; }
    public Guid? SessionId { get; init; }

    /// <summary>Monster only: which template spawned it.</summary>
    public int TemplateId { get; init; }

    /// <summary>Monster only: spawn point it returns to when it loses its target.</summary>
    public int HomeX { get; set; }
    public int HomeY { get; set; }
    public int SpawnGroupId { get; set; }

    /// <summary>Which map this entity lives on (players move between seed maps).</summary>
    public int MapId { get; set; }

    /// <summary>Monster only: current aggro target (entity id), 0 when idle.</summary>
    public int TargetEntityId { get; set; }

    public long NextAttackAtMs { get; set; }
    public long NextSpecialAtMs { get; set; }
    public int AggroRadius { get; set; } = 6;
    public int AttackIntervalMs { get; set; } = 2500;
    public bool IsBoss { get; set; }

    /// <summary>Player only: accuracy/evasion used when this player is the target of a monster.</summary>
    public int Accuracy { get; set; }
    public int Evasion { get; set; }

    /// <summary>Player only: dead players stay in the world until they respawn.</summary>
    public bool IsDead { get; set; }

    public bool IsAlive => Hp > 0 && !IsDead;

    public int DistanceTo(Entity other) => Math.Abs(X - other.X) + Math.Abs(Y - other.Y);
}

/// <summary>
/// Spawn rule for one monster type. The base values are this project's own design; the extra
/// parameters (aggro radius, attack interval, boss flag) drive the 0.2.0 monster AI.
/// </summary>
public sealed record MonsterTemplate(
    int TemplateId,
    string Name,
    int Level,
    int MaxHp,
    int Attack,
    int Defense,
    int ExpReward,
    int GoldReward,
    string DropItemCode,
    double DropChance,
    int SpawnCount,
    double RespawnSeconds,
    int AggroRadius = 6,
    double AttackIntervalSeconds = 2.5,
    bool IsBoss = false,
    int SpawnGroupId = 0,
    int BossAoeRadius = 3,
    double BossAoeIntervalSeconds = 8.0,
    string Key = "",
    IReadOnlyList<string>? SpawnMapKeys = null,
    int MagicDefense = 0,
    double MoveSpeed = 1.0,
    IReadOnlyList<string>? DropItemCodes = null)
{
    /// <summary>Seed map keys this monster spawns on (empty when the seed does not say).</summary>
    public IReadOnlyList<string> SpawnMaps => SpawnMapKeys ?? Array.Empty<string>();

    /// <summary>
    /// 모든 드롭 후보(seed-mvp monsters.drop). 비어 있으면 <see cref="DropItemCode"/> 한 종류다.
    /// 첫 후보가 기존 경로(전리품)와 호환되는 대표 드롭이다.
    /// </summary>
    public IReadOnlyList<string> DropCodes =>
        DropItemCodes is { Count: > 0 } ? DropItemCodes : (DropItemCode.Length > 0 ? new[] { DropItemCode } : Array.Empty<string>());

    public static IReadOnlyList<MonsterTemplate> Default { get; } = new List<MonsterTemplate>
    {
        new(1, "들늑대", 1, 40, 6, 1, 12, 8, "moon_shard", 0.35, 12, 8, 5, 2.5),
        new(2, "그림자 박쥐", 3, 70, 11, 3, 26, 17, "moon_shard", 0.45, 8, 12, 7, 2.0),
        new(3, "돌 골렘", 6, 180, 21, 8, 70, 48, "leather_armor", 0.20, 4, 25, 4, 3.2),
        // Boss: slow, wide aggro and a periodic area attack (one pattern, per the 0.2.0 scope).
        new(4, "달그림자 우두머리", 10, 900, 34, 14, 500, 400, "tide_shard", 0.60, 1, 90, 9, 3.0, true, 1, 4, 9.0),
    };
}

/// <summary>
/// One map. With seed data the server runs all seed maps and moves players along the seed
/// connections; without it, one open field is used.
/// </summary>
public sealed record MapDefinition(
    int Id,
    string Name,
    int Width,
    int Height,
    string Key = "",
    int MinLevel = 1,
    int MaxLevel = 60,
    bool SafeZone = true,
    string Currency = "gold",
    IReadOnlyList<int>? Connections = null,
    IReadOnlyList<string>? MonsterKeys = null)
{
    public static MapDefinition Default { get; } = new(1, "달빛 평원", 256, 256, "field", 1, 60, true, "gold");

    public IReadOnlyList<int> Links => Connections ?? Array.Empty<int>();

    public IReadOnlyList<string> SpawnKeys => MonsterKeys ?? Array.Empty<string>();

    public bool ConnectsTo(int mapId) => Links.Contains(mapId);
}

/// <summary>What happened in the world during one tick that the core must deliver to players.</summary>
public enum WorldEventKind
{
    MonsterAttack = 0,
    BossAoe = 1,
}

/// <summary>A monster hit a player. <see cref="Killed"/> means the player's HP reached zero.</summary>
public sealed record WorldEvent(
    WorldEventKind Kind,
    int SourceEntityId,
    int TargetEntityId,
    int Damage,
    bool Killed,
    string SourceName,
    bool Critical = false);
