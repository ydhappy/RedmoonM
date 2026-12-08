using RedmoonM.Server.Combat;

namespace RedmoonM.Server.World;

/// <summary>
/// The simulation world: entities, monster AI, spawning and respawn. It contains no networking and
/// no database access, which keeps it directly unit testable.
/// </summary>
public sealed class GameWorld
{
    private readonly Dictionary<int, Entity> _entities = new();
    private readonly Dictionary<int, long> _monsterRespawnAtMs = new();
    private readonly List<WorldEvent> _events = new();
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

    /// <summary>Events collected since the last <see cref="DrainEvents"/>.</summary>
    public IReadOnlyList<WorldEvent> Events => _events;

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
            HomeX = ClampX(x),
            HomeY = ClampY(y),
            Hp = hp,
            MaxHp = maxHp,
            Mp = mp,
            MaxMp = maxMp,
            Level = level,
            Attack = 8,
            Defense = 3,
            IsDead = false,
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

        if (!entity.IsAlive)
        {
            rejection = "dead";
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

    /// <summary>Places a player at a tile (respawn, GM teleport).</summary>
    public void Teleport(Entity entity, int x, int y)
    {
        entity.X = ClampX(x);
        entity.Y = ClampY(y);
    }

    /// <summary>Spawns one extra monster at a tile (GM summon).</summary>
    public Entity SpawnMonster(MonsterTemplate template, int x, int y)
    {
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
            X = ClampX(x),
            Y = ClampY(y),
            HomeX = ClampX(x),
            HomeY = ClampY(y),
            SpawnGroupId = template.SpawnGroupId,
            AggroRadius = template.AggroRadius,
            AttackIntervalMs = (int)(template.AttackIntervalSeconds * 1000),
            IsBoss = template.IsBoss,
        };

        _entities[entity.Id] = entity;
        return entity;
    }

    public MonsterTemplate? Template(int templateId) => _templates.FirstOrDefault(t => t.TemplateId == templateId);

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

    /// <summary>Living monsters inside a radius, used by area skills.</summary>
    public List<Entity> NearbyMonsters(int x, int y, int radius, int max)
    {
        var result = _entities.Values
            .Where(e => e.Kind == EntityKind.Monster && e.IsAlive
                        && Math.Abs(e.X - x) + Math.Abs(e.Y - y) <= radius)
            .OrderBy(e => Math.Abs(e.X - x) + Math.Abs(e.Y - y))
            .ThenBy(e => e.Id)
            .ToList();

        if (result.Count > max)
        {
            result.RemoveRange(max, result.Count - max);
        }

        return result;
    }

    /// <summary>Marks a monster dead and schedules its respawn at its home point.</summary>
    public void KillMonster(Entity monster, long nowMs)
    {
        monster.Hp = 0;
        monster.TargetEntityId = 0;
        var respawnSeconds = _templates.FirstOrDefault(t => t.TemplateId == monster.TemplateId)?.RespawnSeconds ?? 10;
        _monsterRespawnAtMs[monster.Id] = nowMs + (long)(respawnSeconds * 1000);
    }

    /// <summary>Kills a player entity: it stays in the world as a corpse until it respawns.</summary>
    public void KillPlayer(Entity player)
    {
        player.Hp = 0;
        player.IsDead = true;
        player.TargetEntityId = 0;
    }

    /// <summary>Brings a player back at full health on the given tile.</summary>
    public void RespawnPlayer(Entity player, int x, int y, int hp)
    {
        player.IsDead = false;
        player.Hp = Math.Max(1, hp);
        Teleport(player, x, y);
    }

    public IReadOnlyList<WorldEvent> DrainEvents()
    {
        if (_events.Count == 0)
        {
            return Array.Empty<WorldEvent>();
        }

        var copy = _events.ToList();
        _events.Clear();
        return copy;
    }

    /// <summary>Advances respawn timers, monster AI and idle movement.</summary>
    public void Tick(long nowMs)
    {
        _tick++;

        RespawnMonsters(nowMs);
        RunMonsterAi(nowMs);
        RunBossPatterns(nowMs);

        // A slow wander keeps snapshots moving even when no player is next to a monster.
        foreach (var entity in _entities.Values)
        {
            if (entity.Kind != EntityKind.Monster || !entity.IsAlive || entity.TargetEntityId != 0)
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

    private void RespawnMonsters(long nowMs)
    {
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
                    entity.X = entity.HomeX;
                    entity.Y = entity.HomeY;
                    entity.TargetEntityId = 0;
                    entity.NextAttackAtMs = 0;
                    _monsterRespawnAtMs.Remove(entity.Id);
                }
            }
        }
    }

    /// <summary>
    /// Aggro → chase → attack. A monster picks the closest living player inside its aggro radius,
    /// steps one tile per tick towards it, and hits it when adjacent and its attack timer is ready.
    /// When the target dies or runs further than the leash, the monster walks home.
    /// </summary>
    private void RunMonsterAi(long nowMs)
    {
        const int leash = 14;
        var players = _entities.Values.Where(e => e.Kind == EntityKind.Player && e.IsAlive).ToList();
        if (players.Count == 0)
        {
            return;
        }

        foreach (var monster in _entities.Values.Where(e => e.Kind == EntityKind.Monster && e.IsAlive).ToList())
        {
            var target = monster.TargetEntityId != 0 ? FindEntity(monster.TargetEntityId) : null;

            if (target is not null && (!target.IsAlive || target.Kind != EntityKind.Player
                                       || target.DistanceTo(monster) > leash))
            {
                monster.TargetEntityId = 0;
                target = null;
            }

            if (target is null)
            {
                target = players
                    .Where(p => p.DistanceTo(monster) <= monster.AggroRadius)
                    .OrderBy(p => p.DistanceTo(monster))
                    .ThenBy(p => p.Id)
                    .FirstOrDefault();

                if (target is null)
                {
                    ContinueHome(monster);
                    continue;
                }

                monster.TargetEntityId = target.Id;
            }

            var distance = target.DistanceTo(monster);
            if (distance > 1)
            {
                StepTowards(monster, target);
                continue;
            }

            if (nowMs < monster.NextAttackAtMs)
            {
                continue;
            }

            monster.NextAttackAtMs = nowMs + monster.AttackIntervalMs;
            ExecuteAttack(monster, target);
        }
    }

    private void ExecuteAttack(Entity monster, Entity target)
    {
        var hit = CombatSystem.ComputeAttack(monster.Attack, target.Defense, _random, out var critical);
        target.Hp = Math.Max(0, target.Hp - hit);
        var killed = target.Hp == 0;
        _events.Add(new WorldEvent(WorldEventKind.MonsterAttack, monster.Id, target.Id, hit, killed, monster.Name, critical));

        if (killed)
        {
            KillPlayer(target);
        }
    }

    /// <summary>
    /// Boss pattern: every <see cref="MonsterTemplate.BossAoeIntervalSeconds"/> a boss standing next
    /// to a player sweeps a small area, hitting every living player inside it.
    /// </summary>
    public void TickBoss(Entity boss, long nowMs, int radius, long intervalMs)
    {
        if (!boss.IsAlive)
        {
            return;
        }

        if (nowMs < boss.NextSpecialAtMs)
        {
            return;
        }

        var targets = _entities.Values
            .Where(e => e.Kind == EntityKind.Player && e.IsAlive && e.DistanceTo(boss) <= radius)
            .ToList();

        if (targets.Count == 0)
        {
            return;
        }

        boss.NextSpecialAtMs = nowMs + intervalMs;
        foreach (var target in targets)
        {
            var hit = (int)Math.Round(CombatSystem.ComputeAttack((int)Math.Round(boss.Attack * 1.3), target.Defense, _random, out var critical) * 1.2);
            target.Hp = Math.Max(0, target.Hp - hit);
            var killed = target.Hp == 0;
            _events.Add(new WorldEvent(WorldEventKind.BossAoe, boss.Id, target.Id, Math.Max(1, hit), killed, boss.Name, critical));
            if (killed)
            {
                KillPlayer(target);
            }
        }
    }

    private void StepTowards(Entity monster, Entity target)
    {
        var dx = Math.Sign(target.X - monster.X);
        var dy = Math.Sign(target.Y - monster.Y);
        monster.X = ClampX(monster.X + dx);
        monster.Y = ClampY(monster.Y + dy);
    }

    private void ContinueHome(Entity monster)
    {
        if (monster.X == monster.HomeX && monster.Y == monster.HomeY)
        {
            return;
        }

        monster.X = ClampX(monster.X + Math.Sign(monster.HomeX - monster.X));
        monster.Y = ClampY(monster.Y + Math.Sign(monster.HomeY - monster.Y));
    }

    /// <summary>
    /// Spawns monsters in a ring around the map centre (where new characters appear) so a player
    /// meets one within a few seconds of entering the world. Bosses spawn once, in a fixed corner.
    /// </summary>
    private void SpawnInitialMonsters()
    {
        var centreX = Map.Width / 2;
        var centreY = Map.Height / 2;

        foreach (var template in _templates)
        {
            for (var i = 0; i < template.SpawnCount; i++)
            {
                int x;
                int y;
                if (template.IsBoss)
                {
                    x = ClampX(centreX + 40);
                    y = ClampY(centreY - 40);
                }
                else
                {
                    var angle = _random.NextDouble() * Math.PI * 2;
                    var distance = 5.0 + _random.NextDouble() * 22.0;
                    x = ClampX(centreX + (int)Math.Round(Math.Cos(angle) * distance));
                    y = ClampY(centreY + (int)Math.Round(Math.Sin(angle) * distance));
                }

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
                    X = x,
                    Y = y,
                    HomeX = x,
                    HomeY = y,
                    SpawnGroupId = template.SpawnGroupId,
                    AggroRadius = template.AggroRadius,
                    AttackIntervalMs = (int)(template.AttackIntervalSeconds * 1000),
                    IsBoss = template.IsBoss,
                };
                _entities[entity.Id] = entity;
            }
        }
    }

    /// <summary>Chases and boss patterns for one tick. Called by <see cref="Tick"/>.</summary>
    internal void RunBossPatterns(long nowMs)
    {
        foreach (var monster in _entities.Values.Where(e => e.Kind == EntityKind.Monster && e.IsAlive && e.IsBoss))
        {
            var template = _templates.FirstOrDefault(t => t.TemplateId == monster.TemplateId);
            if (template is null)
            {
                continue;
            }

            TickBoss(monster, nowMs, template.BossAoeRadius, (long)(template.BossAoeIntervalSeconds * 1000));
        }
    }
}
