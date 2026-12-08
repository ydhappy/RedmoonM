namespace RedmoonM.Server.World;

public static class EntityKind
{
    public const byte Player = 0;
    public const byte Monster = 1;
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

    /// <summary>Player only.</summary>
    public long? CharacterId { get; init; }

    public long? AccountId { get; init; }
    public Guid? SessionId { get; init; }

    /// <summary>Monster only: which template spawned it.</summary>
    public int TemplateId { get; init; }

    public bool IsAlive => Hp > 0;

    public int DistanceTo(Entity other) => Math.Abs(X - other.X) + Math.Abs(Y - other.Y);
}

/// <summary>Spawn rule for one monster type. Placeholder, self-authored content.</summary>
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
    double RespawnSeconds)
{
    public static IReadOnlyList<MonsterTemplate> Default { get; } = new List<MonsterTemplate>
    {
        new(1, "들늑대", 1, 40, 6, 1, 12, 8, "moon_shard", 0.35, 12, 8),
        new(2, "그림자 박쥐", 3, 70, 11, 3, 26, 17, "moon_shard", 0.45, 8, 12),
        new(3, "돌 골렘", 6, 180, 21, 8, 70, 48, "leather_armor", 0.20, 4, 25),
    };
}

/// <summary>One map. The project ships a single open field map for the vertical slice.</summary>
public sealed record MapDefinition(int Id, string Name, int Width, int Height)
{
    public static MapDefinition Default { get; } = new(1, "달빛 평원", 256, 256);
}
