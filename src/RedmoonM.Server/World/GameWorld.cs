using RedmoonM.Server.Combat;
using RedmoonM.Server.Mvp;
using RedmoonM.Server.Seeding;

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
    private readonly Dictionary<int, MapDefinition> _maps;
    private readonly IRandom _random;
    private readonly MvpSpawnPlan? _spawnPlan;
    private readonly MvpWorld? _mvpWorld;
    private readonly Dictionary<int, double> _stepCredit = new();
    private int _nextEntityId = 100;
    private int _tick;

    public GameWorld(MapDefinition map, IEnumerable<MonsterTemplate> templates, IRandom? random = null)
        : this(new[] { map }, templates, random)
    {
    }

    public GameWorld(IEnumerable<MapDefinition> maps, IEnumerable<MonsterTemplate> templates, IRandom? random = null, MvpSpawnPlan? spawnPlan = null, MvpWorld? mvpWorld = null)
    {
        var list = maps.ToList();
        if (list.Count == 0)
        {
            list.Add(MapDefinition.Default);
        }

        _maps = list.GroupBy(m => m.Id).ToDictionary(g => g.Key, g => g.First());
        Map = list[0];
        _templates = templates.ToList();
        _random = random ?? SharedRandom.Instance;
        _spawnPlan = spawnPlan;
        _mvpWorld = mvpWorld;
        SpawnInitialMonsters();
    }

    /// <summary>MVP 프로필이면 seed-mvp 좌표·수치로 스폰했다는 뜻이다.</summary>
    public bool UsesMvpRules => _spawnPlan is not null;

    /// <summary>world.json 격자(걷기·지역·포털). 레거시 프로필에서는 null.</summary>
    public MvpWorld? Terrain => _mvpWorld;

    /// <summary>Primary map (first one); kept for single-map callers.</summary>
    public MapDefinition Map { get; }

    public IReadOnlyCollection<MapDefinition> Maps => _maps.Values;

    public MapDefinition MapFor(int mapId) => _maps.TryGetValue(mapId, out var map) ? map : Map;

    public bool HasMap(int mapId) => _maps.ContainsKey(mapId);

    public int TickCount => _tick;

    public IReadOnlyCollection<Entity> Entities => _entities.Values;

    public int PlayerCount => _entities.Values.Count(e => e.Kind == EntityKind.Player);

    /// <summary>Events collected since the last <see cref="DrainEvents"/>.</summary>
    public IReadOnlyList<WorldEvent> Events => _events;

    public Entity? FindEntity(int entityId) => _entities.TryGetValue(entityId, out var entity) ? entity : null;

    public Entity AddPlayer(string name, long characterId, long accountId, Guid sessionId, int x, int y, int hp, int maxHp, int mp, int maxMp, int level, int mapId = 0)
    {
        var map = MapFor(mapId);
        var entity = new Entity
        {
            MapId = map.Id,
            Id = _nextEntityId++,
            Kind = EntityKind.Player,
            Name = name,
            CharacterId = characterId,
            AccountId = accountId,
            SessionId = sessionId,
            X = Math.Clamp(x, 0, map.Width - 1),
            Y = Math.Clamp(y, 0, map.Height - 1),
            HomeX = Math.Clamp(x, 0, map.Width - 1),
            HomeY = Math.Clamp(y, 0, map.Height - 1),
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

    public int ClampX(int x, int mapId = 0) => Math.Clamp(x, 0, MapFor(mapId).Width - 1);

    public int ClampY(int y, int mapId = 0) => Math.Clamp(y, 0, MapFor(mapId).Height - 1);

    /// <summary>Moves a player to another map along a seed connection and places them at its centre.</summary>
    public bool ChangeMap(Entity player, int targetMapId, out string? rejection)
    {
        rejection = null;
        if (player.Kind != EntityKind.Player)
        {
            rejection = "only players move between maps";
            return false;
        }

        if (!_maps.TryGetValue(targetMapId, out var target))
        {
            rejection = "unknown map";
            return false;
        }

        if (!MapFor(player.MapId).ConnectsTo(targetMapId))
        {
            rejection = "maps are not connected";
            return false;
        }

        player.MapId = target.Id;
        player.TargetEntityId = 0;
        player.X = target.Width / 2;
        player.Y = target.Height / 2;
        player.HomeX = player.X;
        player.HomeY = player.Y;
        return true;
    }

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

        var cx = ClampX(targetX, entity.MapId);
        var cy = ClampY(targetY, entity.MapId);
        var dx = cx - entity.X;
        var dy = cy - entity.Y;

        // Chebyshev distance: a diagonal step counts as one tile, so an 8-tile diagonal move passes.
        if (Math.Max(Math.Abs(dx), Math.Abs(dy)) > maxStep)
        {
            rejection = "too far";
            return false;
        }

        // C1: world.json walkable 기준 이동 판정 — 바다·강·산·절벽·성벽을 가로지르는 요청은 거절한다.
        if (_mvpWorld is not null && !_mvpWorld.HasWalkablePath(entity.X, entity.Y, cx, cy))
        {
            rejection = "impassable terrain";
            return false;
        }

        entity.X = cx;
        entity.Y = cy;
        return true;
    }

    /// <summary>이 타일에 출발 포털이 있으면 그 포털(world.json portals 8개).</summary>
    public MvpWorldPortal? PortalAt(int x, int y) => _mvpWorld?.PortalFrom(x, y);

    /// <summary>월드 격자 기준 지역 id(레거시면 빈 문자열).</summary>
    public string RegionIdAt(int x, int y) => _mvpWorld?.RegionAt(x, y)?.Id ?? string.Empty;

    /// <summary>Places a player at a tile (respawn, GM teleport).</summary>
    public void Teleport(Entity entity, int x, int y)
    {
        entity.X = ClampX(x, entity.MapId);
        entity.Y = ClampY(y, entity.MapId);
    }

    /// <summary>Spawns one extra monster at a tile (GM summon).</summary>
    public Entity SpawnMonster(MonsterTemplate template, int x, int y, int mapId = 0)
    {
        var map = MapFor(mapId);
        return CreateMonster(template, map, Math.Clamp(x, 0, map.Width - 1), Math.Clamp(y, 0, map.Height - 1));
    }

    /// <summary>Creates one monster entity at a tile and registers it.</summary>
    private Entity CreateMonster(MonsterTemplate template, MapDefinition map, int x, int y)
    {
        var entity = new Entity
        {
            MapId = map.Id,
            Id = _nextEntityId++,
            Kind = EntityKind.Monster,
            Name = template.Name,
            TemplateId = template.TemplateId,
            Level = template.Level,
            Hp = template.MaxHp,
            MaxHp = template.MaxHp,
            Attack = template.Attack,
            Defense = template.Defense,
            MagicDefense = template.MagicDefense,
            MoveSpeed = template.MoveSpeed,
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
        return entity;
    }

    /// <summary>Places a non-combat NPC on the map (MVP map-plaza.json spawns).</summary>
    public Entity SpawnNpc(string name, int npcId, int x, int y, int mapId = 0)
    {
        var map = MapFor(mapId);
        var entity = new Entity
        {
            MapId = map.Id,
            Id = _nextEntityId++,
            Kind = EntityKind.Npc,
            NpcId = npcId,
            Name = name,
            Level = 0,
            Hp = 1,
            MaxHp = 1,
            X = Math.Clamp(x, 0, map.Width - 1),
            Y = Math.Clamp(y, 0, map.Height - 1),
        };

        _entities[entity.Id] = entity;
        return entity;
    }

    /// <summary>NPCs standing on a map (interact 거리 판정용).</summary>
    public IReadOnlyList<Entity> Npcs(int mapId = 0) =>
        _entities.Values.Where(e => e.Kind == EntityKind.Npc && (mapId == 0 || e.MapId == mapId)).ToList();

    public MonsterTemplate? Template(int templateId) => _templates.FirstOrDefault(t => t.TemplateId == templateId);

    /// <summary>Living entities within manhattan radius, closest first.</summary>
    public List<Entity> Nearby(int x, int y, int radius, int max, int excludeEntityId, int mapId = 0)
    {
        var result = new List<Entity>();
        foreach (var entity in _entities.Values)
        {
            if (entity.Id == excludeEntityId || !entity.IsAlive || (mapId != 0 && entity.MapId != mapId))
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
    public List<Entity> NearbyMonsters(int x, int y, int radius, int max, int mapId = 0)
    {
        var result = _entities.Values
            .Where(e => e.Kind == EntityKind.Monster && e.IsAlive
                        && (mapId == 0 || e.MapId == mapId)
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
                var nx = ClampX(entity.X + _random.Next(-1, 2), entity.MapId);
                var ny = ClampY(entity.Y + _random.Next(-1, 2), entity.MapId);
                if (_mvpWorld is null || _mvpWorld.IsWalkable(nx, ny))
                {
                    entity.X = nx;
                    entity.Y = ny;
                }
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
                                       || target.MapId != monster.MapId
                                       || target.DistanceTo(monster) > leash))
            {
                monster.TargetEntityId = 0;
                target = null;
            }

            if (target is null)
            {
                target = players
                    .Where(p => p.MapId == monster.MapId && p.DistanceTo(monster) <= monster.AggroRadius)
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
        int hit;
        bool critical;
        if (UsesMvpRules)
        {
            // MVP: 물리 공식(atk × 1.0 × (1 − def/(def+120)) × rand(0.9,1.1))
            critical = false;
            hit = MvpFormulas.PhysicalDamage(monster.Attack, 100, target.Defense, MvpFormulas.DamageRoll(_random.NextDouble()));
        }
        else
        {
            hit = CombatSystem.ComputeAttack(monster.Attack, target.Defense, _random, out critical);
        }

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
            .Where(e => e.Kind == EntityKind.Player && e.IsAlive && e.MapId == boss.MapId && e.DistanceTo(boss) <= radius)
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
        if (!MvpStep(monster))
        {
            return;
        }

        var dx = Math.Sign(target.X - monster.X);
        var dy = Math.Sign(target.Y - monster.Y);
        var nx = ClampX(monster.X + dx, monster.MapId);
        var ny = ClampY(monster.Y + dy, monster.MapId);
        if (_mvpWorld is not null && !_mvpWorld.IsWalkable(nx, ny))
        {
            return;
        }

        monster.X = nx;
        monster.Y = ny;
    }

    /// <summary>
    /// MVP 이동 속도(seed-mvp speed 0.7~1.6)를 틱 누적기로 반영한다. 1.0 이면 매 틱 움직인다.
    /// 속도가 1 미만인 몬스터는 몇 틱에 한 번만 한 칸 움직인다(20Hz 기준).
    /// </summary>
    private bool MvpStep(Entity monster)
    {
        if (!UsesMvpRules)
        {
            return true;
        }

        var speed = monster.MoveSpeed <= 0 ? 1.0 : Math.Min(monster.MoveSpeed, 4.0);
        _stepCredit.TryGetValue(monster.Id, out var credit);
        credit += speed;
        if (credit < 1.0)
        {
            _stepCredit[monster.Id] = credit;
            return false;
        }

        _stepCredit[monster.Id] = credit - 1.0;
        return true;
    }

    private void ContinueHome(Entity monster)
    {
        if (monster.X == monster.HomeX && monster.Y == monster.HomeY)
        {
            return;
        }

        monster.X = ClampX(monster.X + Math.Sign(monster.HomeX - monster.X), monster.MapId);
        monster.Y = ClampY(monster.Y + Math.Sign(monster.HomeY - monster.Y), monster.MapId);
    }

    /// <summary>
    /// Spawns monsters in a ring around the map centre (where new characters appear) so a player
    /// meets one within a few seconds of entering the world. Bosses spawn once, in a fixed corner.
    /// </summary>
    /// <summary>
    /// Spawns monsters per map. Maps that list their own monsters (seed maps.json) get exactly those,
    /// around the map centre; templates that name spawn maps are placed there; everything else falls
    /// back to the primary map ring so a single-map world still works.
    /// </summary>
    private void SpawnInitialMonsters()
    {
        // MVP: map-plaza.json 의 좌표 그대로 몬스터·NPC 를 배치한다.
        // world.json 격자가 있으면 플라자 상세 배치를 시작 마을 지역(dawn_plaza) 가운데에 얹고,
        // 걷을 수 없는 칸은 같은 지역 안의 가장 가까운 걷는 칸으로 스냅한다(docs/23 §5).
        if (_spawnPlan is not null)
        {
            var map = MapFor(_spawnPlan.MapId);
            var (offsetX, offsetY) = _mvpWorld is not null && _spawnPlan.LocalWidth > 0
                ? _mvpWorld.RegionOffset(_spawnPlan.RegionId, _spawnPlan.LocalWidth, _spawnPlan.LocalHeight)
                : (0, 0);

            (int X, int Y) Place(int x, int y)
            {
                if (_mvpWorld is null)
                {
                    return (Math.Clamp(x, 0, map.Width - 1), Math.Clamp(y, 0, map.Height - 1));
                }

                return _mvpWorld.SnapToWalkable(x + offsetX, y + offsetY, _spawnPlan.RegionId);
            }

            foreach (var spawn in _spawnPlan.Monsters)
            {
                var template = _templates.FirstOrDefault(t => t.TemplateId == spawn.MonsterId);
                if (template is null)
                {
                    continue;
                }

                for (var i = 0; i < spawn.Count; i++)
                {
                    // 같은 좌표에 여러 마리가 서지 않도록 한 칸씩만 벌려 놓는다.
                    var (x, y) = Place(spawn.X + (i % 2), spawn.Y + (i / 2));
                    CreateMonster(template, map, x, y);
                }
            }

            foreach (var spawn in _spawnPlan.Npcs)
            {
                var (x, y) = Place(spawn.X, spawn.Y);
                var name = MvpProfile.Catalog?.Npc(spawn.NpcId)?.Name ?? $"NPC{spawn.NpcId}";
                SpawnNpc(name, spawn.NpcId, x, y, map.Id);
            }

            return;
        }

        var placed = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        foreach (var map in _maps.Values)
        {
            foreach (var key in map.SpawnKeys)
            {
                var template = _templates.FirstOrDefault(t => string.Equals(t.Key, key, StringComparison.OrdinalIgnoreCase));
                if (template is null)
                {
                    continue;
                }

                placed.Add($"{map.Id}:{template.TemplateId}");
                SpawnRing(map, template);
            }

            foreach (var template in _templates.Where(t => t.SpawnMaps.Any(k => string.Equals(k, map.Key, StringComparison.OrdinalIgnoreCase))))
            {
                if (placed.Contains($"{map.Id}:{template.TemplateId}"))
                {
                    continue;
                }

                placed.Add($"{map.Id}:{template.TemplateId}");
                SpawnRing(map, template);
            }
        }

        // Fallback: either a map without seed spawns or templates without seed map lists go on the primary map.
        foreach (var template in _templates)
        {
            if (placed.Any(p => p.Split(':')[1] == template.TemplateId.ToString()))
            {
                continue;
            }

            placed.Add($"{Map.Id}:{template.TemplateId}");
            SpawnRing(Map, template);
        }
    }

    private void SpawnRing(MapDefinition map, MonsterTemplate template)
    {
        var centreX = map.Width / 2;
        var centreY = map.Height / 2;
        var count = Math.Max(1, template.SpawnCount);

        for (var i = 0; i < count; i++)
        {
            int x;
            int y;
            if (template.IsBoss)
            {
                x = Math.Clamp(centreX + 40, 0, map.Width - 1);
                y = Math.Clamp(centreY - 40, 0, map.Height - 1);
            }
            else
            {
                var angle = _random.NextDouble() * Math.PI * 2;
                var distance = 5.0 + _random.NextDouble() * 22.0;
                x = Math.Clamp(centreX + (int)Math.Round(Math.Cos(angle) * distance), 0, map.Width - 1);
                y = Math.Clamp(centreY + (int)Math.Round(Math.Sin(angle) * distance), 0, map.Height - 1);
            }

            var entity = CreateMonster(template, map, x, y);
            entity.SpawnGroupId = template.SpawnGroupId;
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
