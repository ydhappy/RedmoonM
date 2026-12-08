namespace RedmoonM.Server.World;

/// <summary>
/// The simulation world: entities, monster spawning and respawn. It contains no networking and no
/// database access, which keeps it directly unit testable.
/// </summary>
public sealed class GameWorld
{
    private readonly Dictionary<int, Entity> _entities = new();
    private readonly Dictionary<int, long> _monsterRespawnAtMs = new();
    private readonly IReadOnlyList<MonsterTemplate> _templates;
    private readonly IRandom _random;
    private int _nextEntityId = 100;
    private int _tick;

    public GameWorld(MapDefinition map, IEnumerable<MonsterTemplate> templates, IRandom? random = null)
    {
        Map = map;
        _templates = templates.ToList();
        _random = random ?? SharedRandom.Instance;
        SpawnInitialMonsters();
    }

    public MapDefinition Map { get; }

    public int TickCount => _tick;

    public IReadOnlyCollection<Entity> Entities => _entities.Values;

    public int PlayerCount => _entities.Values.Count(e => e.Kind == EntityKind.Player);

    public Entity? FindEntity(int entityId) => _entities.TryGetValue(entityId, out var entity) ? entity : null;

    public Entity AddPlayer(string name, long characterId, long accountId, Guid sessionId, int x, int y, int hp, int maxHp, int mp, int maxMp, int level)
    {
        var entity = new Entity
        {
            Id = _nextEntityId++,
            Kind = EntityKind.Player,
            Name = name,
            CharacterId = characterId,
            AccountId = accountId,
            SessionId = sessionId,
            X = ClampX(x),
            Y = ClampY(y),
            Hp = hp,
            MaxHp = maxHp,
            Mp = mp,
            MaxMp = maxMp,
            Level = level,
            Attack = 8,
            Defense = 3,
        };

        _entities[entity.Id] = entity;
        return entity;
    }

    public bool RemovePlayer(int entityId)
    {
        if (!_entities.TryGetValue(entityId, out var entity) || entity.Kind != EntityKind.Player)
        {
            return false;
        }

        return _entities.Remove(entityId);
    }

    public int ClampX(int x) => Math.Clamp(x, 0, Map.Width - 1);

    public int ClampY(int y) => Math.Clamp(y, 0, Map.Height - 1);

    /// <summary>Moves a player at most <paramref name="maxStep"/> tiles towards the requested tile.</summary>
    public bool TryMove(Entity entity, int targetX, int targetY, int maxStep, out string? rejection)
    {
        rejection = null;
        if (entity.Kind != EntityKind.Player)
        {
            rejection = "only players move";
            return false;
        }

        var cx = ClampX(targetX);
        var cy = ClampY(targetY);
        var dx = cx - entity.X;
        var dy = cy - entity.Y;

        // Chebyshev distance: a diagonal step counts as one tile, so an 8-tile diagonal move passes.
        if (Math.Max(Math.Abs(dx), Math.Abs(dy)) > maxStep)
        {
            rejection = "too far";
            return false;
        }

        entity.X = cx;
        entity.Y = cy;
        return true;
    }

    /// <summary>Living entities within manhattan radius, closest first.</summary>
    public List<Entity> Nearby(int x, int y, int radius, int max, int excludeEntityId)
    {
        var result = new List<Entity>();
        foreach (var entity in _entities.Values)
        {
            if (entity.Id == excludeEntityId || !entity.IsAlive)
            {
                continue;
            }

            if (Math.Abs(entity.X - x) + Math.Abs(entity.Y - y) <= radius)
            {
                result.Add(entity);
            }
        }

        result.Sort((a, b) =>
        {
            var da = Math.Abs(a.X - x) + Math.Abs(a.Y - y);
            var db = Math.Abs(b.X - x) + Math.Abs(b.Y - y);
            return da != db ? da.CompareTo(db) : a.Id.CompareTo(b.Id);
        });

        if (result.Count > max)
        {
            result.RemoveRange(max, result.Count - max);
        }

        return result;
    }

    /// <summary>Marks a monster dead and schedules its respawn.</summary>
    public void KillMonster(Entity monster, long nowMs)
    {
        monster.Hp = 0;
        var respawnSeconds = _templates.FirstOrDefault(t => t.TemplateId == monster.TemplateId)?.RespawnSeconds ?? 10;
        _monsterRespawnAtMs[monster.Id] = nowMs + (long)(respawnSeconds * 1000);
    }

    /// <summary>Advances respawn timers and idle monster movement.</summary>
    public void Tick(long nowMs)
    {
        _tick++;
        foreach (var entity in _entities.Values)
        {
            if (entity.Kind != EntityKind.Monster || entity.IsAlive)
            {
                continue;
            }

            if (_monsterRespawnAtMs.TryGetValue(entity.Id, out var at) && nowMs >= at)
            {
                var template = _templates.FirstOrDefault(t => t.TemplateId == entity.TemplateId);
                if (template is not null)
                {
                    entity.Hp = template.MaxHp;
                    entity.X = ClampX(entity.X + _random.Next(-2, 3));
                    entity.Y = ClampY(entity.Y + _random.Next(-2, 3));
                }
            }
        }

        // A slow wander keeps snapshots moving even when no player is next to a monster.
        foreach (var entity in _entities.Values)
        {
            if (entity.Kind != EntityKind.Monster || !entity.IsAlive)
            {
                continue;
            }

            if (_random.NextDouble() < 0.02)
            {
                entity.X = ClampX(entity.X + _random.Next(-1, 2));
                entity.Y = ClampY(entity.Y + _random.Next(-1, 2));
            }
        }
    }

    /// <summary>
    /// Spawns monsters in a ring around the map centre (where new characters appear) so a player
    /// meets one within a few seconds of entering the world.
    /// </summary>
    private void SpawnInitialMonsters()
    {
        var centreX = Map.Width / 2;
        var centreY = Map.Height / 2;

        foreach (var template in _templates)
        {
            for (var i = 0; i < template.SpawnCount; i++)
            {
                var angle = _random.NextDouble() * Math.PI * 2;
                var distance = 5.0 + _random.NextDouble() * 22.0;
                var entity = new Entity
                {
                    Id = _nextEntityId++,
                    Kind = EntityKind.Monster,
                    Name = template.Name,
                    TemplateId = template.TemplateId,
                    Level = template.Level,
                    Hp = template.MaxHp,
                    MaxHp = template.MaxHp,
                    Attack = template.Attack,
                    Defense = template.Defense,
                    X = ClampX(centreX + (int)Math.Round(Math.Cos(angle) * distance)),
                    Y = ClampY(centreY + (int)Math.Round(Math.Sin(angle) * distance)),
                };
                _entities[entity.Id] = entity;
            }
        }
    }
}
