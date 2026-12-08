using System.Text.Json;
using RedmoonM.Server.Mvp;
using RedmoonM.Server.World;

namespace RedmoonM.Server.Seeding;

// ---------------------------------------------------------------- seed-mvp 모델
// seed-mvp/*.json 은 숫자 id 를 그대로 쓴다(아이템 1001~, 몬스터 5001~, NPC 7001~, 스킬 10001~).
// 기존 seed/*.json(문자 코드)과 섞이지 않도록 여기서만 다룬다.

public sealed record MvpClassDef(
    int Id,
    string Code,
    string Name,
    string Weapon,
    string Role,
    int Str,
    int Agi,
    int Int,
    int Vit,
    int Hp,
    int Mp,
    double AtkSpeed,
    int GrowthHp,
    int GrowthMp,
    double GrowthAtk,
    double GrowthDef,
    IReadOnlyList<int> Skills,
    int BaseAtk = 0,
    int BaseMatk = 0,
    int BaseDef = 0,
    int BaseMdef = 0,
    double GrowthMatk = 0,
    double GrowthMdef = 0);

public sealed record MvpItemDef(
    int Id,
    string Code,
    string Name,
    string Kind,
    string Slot,
    int Grade,
    int Price,
    int Stack,
    IReadOnlyDictionary<string, int> Stats,
    IReadOnlyDictionary<string, int> Effect,
    IReadOnlyList<int> Classes)
{
    public int Attack => Stats.TryGetValue("atk", out var v) ? v : 0;

    public int MagicAttack => Stats.TryGetValue("matk", out var v) ? v : 0;

    public int Defense => Stats.TryGetValue("def", out var v) ? v : 0;

    public int Agility => Stats.TryGetValue("agi", out var v) ? v : 0;

    public bool Equippable => Kind is "weapon" or "armor";

    /// <summary>seed 의 kind 를 서버 ItemKinds 로.</summary>
    public byte KindCode => Kind switch
    {
        "weapon" => Protocol.Messages.ItemKinds.Weapon,
        "armor" => Protocol.Messages.ItemKinds.Armor,
        "consume" => Protocol.Messages.ItemKinds.Consume,
        _ => Protocol.Messages.ItemKinds.Material,
    };

    /// <summary>seed 의 slot 을 장비 칸으로. "body" 는 서버의 상의 칸(chest)이다.</summary>
    public string EquipSlot => Slot switch
    {
        "weapon" => Protocol.Messages.EquipSlots.Weapon,
        "shield" => Protocol.Messages.EquipSlots.Shield,
        "body" => Protocol.Messages.EquipSlots.Chest,
        "" => string.Empty,
        _ => Slot,
    };
}

public sealed record MvpMonsterDef(
    int Id,
    string Code,
    string Name,
    int Level,
    int Hp,
    int Atk,
    int Def,
    int Mdef,
    int Exp,
    int Gold,
    double DropRate,
    IReadOnlyList<int> Drop,
    double Speed,
    int Aggro,
    string Grade = "normal",
    int ExpBase = 0)
{
    /// <summary>seed 의 grade 문자열(정본: normal·elite·boss) → 서버 등급.</summary>
    public MvpMonsterGrade GradeKind => MvpFormulas.GradeOf(Grade);

    /// <summary>등급 보정 전 경험치. 시드에 없으면 exp 를 쓴다.</summary>
    public int ExperienceBase => ExpBase > 0 ? ExpBase : Exp;

    /// <summary>등급 보정을 적용한 경험치(expBase × 정예 1.8 · 보스 4.0). 정본의 exp 와 같아진다.</summary>
    public int ExperienceReward => MvpFormulas.ExpReward(ExperienceBase, GradeKind);
}

public sealed record MvpQuestDef(int Id, int TargetMonster, int Count, int RewardGold, int RewardExp);

public sealed record MvpNpcDef(
    int Id,
    string Code,
    string Name,
    string Kind,
    string Dialog,
    IReadOnlyList<int> Sell,
    double BuyRatio,
    MvpQuestDef? Quest);

public sealed record MvpSkillDef(
    int Id,
    int ClassId,
    string Code,
    string Name,
    string Type,
    int Power,
    int Mp,
    double Cd,
    double Range,
    string Fx,
    IReadOnlyDictionary<string, double> Effect)
{
    public int CooldownMs => (int)Math.Round(Cd * 1000);
}

public sealed record MvpMonsterSpawn(int MonsterId, int X, int Y, int Count);

public sealed record MvpNpcSpawn(int NpcId, int X, int Y);

public sealed record MvpMapDef(
    int Id,
    string Code,
    string Name,
    int TileSize,
    int Width,
    int Height,
    string Tileset,
    IReadOnlyDictionary<string, int> Legend,
    IReadOnlyList<string> Rows,
    IReadOnlyList<MvpMonsterSpawn> MonsterSpawns,
    IReadOnlyList<MvpNpcSpawn> NpcSpawns,
    int PlayerX,
    int PlayerY)
{
    /// <summary>행 문자열을 타일 인덱스 격자로. 범례에 없는 문자는 0.</summary>
    public int[,] TileGrid()
    {
        var grid = new int[Height, Width];
        for (var y = 0; y < Math.Min(Height, Rows.Count); y++)
        {
            var row = Rows[y];
            for (var x = 0; x < Math.Min(Width, row.Length); x++)
            {
                grid[y, x] = Legend.TryGetValue(row[x].ToString(), out var tile) ? tile : 0;
            }
        }

        return grid;
    }
}

public sealed record MvpWorldRegion(
    string Id,
    string Name,
    int X,
    int Y,
    int W,
    int H,
    string LevelRange,
    string Kind);

public sealed record MvpWorldPortal(
    string Id,
    string FromMap,
    int FromX,
    int FromY,
    string ToMap,
    int ToX,
    int ToY,
    string Label);

public sealed record MvpWorldSpawn(string Kind, string Region, int X, int Y);

/// <summary>
/// seed/mvp/world.json — 대륙 격자(256×192, 타일 32px). 지역·포털·마을 스폰 좌표를 담는다.
/// 걷기 판정은 <see cref="Walkable"/> 타일 목록만 본다(지형 범례 인덱스 기준).
/// </summary>
public sealed record MvpWorldDef(
    string Id,
    string Name,
    int TileSize,
    int Width,
    int Height,
    IReadOnlyDictionary<int, string> TerrainLegend,
    IReadOnlyList<int> Walkable,
    IReadOnlyList<MvpWorldRegion> Regions,
    IReadOnlyList<MvpWorldPortal> Portals,
    IReadOnlyList<MvpWorldSpawn> Spawns,
    IReadOnlyList<IReadOnlyList<int>> Grid)
{
    /// <summary>격자 밖이면 -1.</summary>
    public int TileAt(int x, int y) =>
        x < 0 || y < 0 || y >= Grid.Count || x >= Grid[y].Count ? -1 : Grid[y][x];

    public bool IsWalkable(int x, int y) => Walkable.Contains(TileAt(x, y));

    public MvpWorldRegion? Region(string id) => Regions.FirstOrDefault(r => r.Id == id);
}

public sealed record MvpSeedBundle(
    string Directory,
    string Version,
    IReadOnlyList<MvpClassDef> Classes,
    IReadOnlyList<MvpItemDef> Items,
    IReadOnlyList<MvpMonsterDef> Monsters,
    IReadOnlyList<MvpNpcDef> Npcs,
    IReadOnlyList<MvpSkillDef> Skills,
    MvpMapDef Map,
    MvpWorldDef? World = null);

/// <summary>
/// seed/mvp/*.json 로더. 기존 <see cref="SeedLoader"/>(seed/*.json)와 별개로 동작하며,
/// 같은 데이터를 기존 런타임 모델로 옮기는 변환은 <see cref="ToLegacyBundle"/> 가 맡는다.
/// </summary>
public static class MvpSeedLoader
{
    public const string Profile = "mvp";

    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        PropertyNameCaseInsensitive = true,
        ReadCommentHandling = JsonCommentHandling.Skip,
        AllowTrailingCommas = true,
    };

    /// <summary>seed/mvp/classes.json 이 있는 폴더를 찾는다(설정 → CWD → 출력 → 상위 6단계).</summary>
    public static string? FindDirectory(string? configured = null)
    {
        var candidates = new List<string>();
        if (!string.IsNullOrWhiteSpace(configured))
        {
            candidates.Add(configured);
        }

        candidates.Add(Directory.GetCurrentDirectory());
        candidates.Add(AppContext.BaseDirectory);

        foreach (var start in candidates.ToList())
        {
            var dir = new DirectoryInfo(Path.GetFullPath(start));
            for (var i = 0; i < 6 && dir is not null; i++)
            {
                // 설정이 seed/mvp 를 직접 가리킬 수도, seed 를 가리킬 수도 있다.
                var direct = Path.Combine(dir.FullName, "classes.json");
                if (File.Exists(direct) && File.Exists(Path.Combine(dir.FullName, "map-plaza.json")))
                {
                    return dir.FullName;
                }

                var nested = Path.Combine(dir.FullName, Profile);
                if (File.Exists(Path.Combine(nested, "classes.json")))
                {
                    return nested;
                }

                // 저장소 루트에서 부를 때는 seed/mvp 다.
                var underSeed = Path.Combine(dir.FullName, "seed", Profile);
                if (File.Exists(Path.Combine(underSeed, "classes.json")))
                {
                    return underSeed;
                }

                dir = dir.Parent;
            }
        }

        return null;
    }

    public static MvpSeedBundle Load(string directory)
    {
        using var classes = Read(directory, "classes.json");
        using var items = Read(directory, "items.json");
        using var monsters = Read(directory, "monsters.json");
        using var npcs = Read(directory, "npcs.json");
        using var skills = Read(directory, "skills.json");
        using var map = Read(directory, "map-plaza.json");

        var classList = new List<MvpClassDef>();
        foreach (var e in Rows(classes, "classes"))
        {
            var baseStats = e.GetProperty("base");
            var growth = e.GetProperty("growth");
            classList.Add(new MvpClassDef(
                Id: e.GetProperty("id").GetInt32(),
                Code: Str(e, "code"),
                Name: Str(e, "name"),
                Weapon: Str(e, "weapon"),
                Role: Str(e, "role"),
                Str: Int(baseStats, "str"),
                Agi: Int(baseStats, "agi"),
                Int: Int(baseStats, "int"),
                Vit: Int(baseStats, "vit"),
                Hp: Int(baseStats, "hp"),
                Mp: Int(baseStats, "mp"),
                AtkSpeed: Dbl(baseStats, "atkSpeed", 1.0),
                GrowthHp: Int(growth, "hp"),
                GrowthMp: Int(growth, "mp"),
                GrowthAtk: Dbl(growth, "atk"),
                GrowthDef: Dbl(growth, "def"),
                Skills: IntList(e, "skills"),
                BaseAtk: Int(baseStats, "atk"),
                BaseMatk: Int(baseStats, "matk"),
                BaseDef: Int(baseStats, "def"),
                BaseMdef: Int(baseStats, "mdef"),
                GrowthMatk: Dbl(growth, "matk"),
                GrowthMdef: Dbl(growth, "mdef")));
        }

        var itemList = new List<MvpItemDef>();
        foreach (var e in Rows(items, "items"))
        {
            itemList.Add(new MvpItemDef(
                Id: e.GetProperty("id").GetInt32(),
                Code: Str(e, "code"),
                Name: Str(e, "name"),
                Kind: Str(e, "kind"),
                Slot: Str(e, "slot"),
                Grade: Int(e, "grade"),
                Price: Int(e, "price"),
                Stack: Math.Max(1, Int(e, "stack", 1)),
                Stats: IntMap(e, "stats"),
                Effect: IntMap(e, "effect"),
                Classes: IntList(e, "classes")));
        }

        var monsterList = new List<MvpMonsterDef>();
        foreach (var e in Rows(monsters, "monsters"))
        {
            monsterList.Add(new MvpMonsterDef(
                Id: e.GetProperty("id").GetInt32(),
                Code: Str(e, "code"),
                Name: Str(e, "name"),
                Level: Int(e, "level", 1),
                Hp: Int(e, "hp", 1),
                Atk: Int(e, "atk"),
                Def: Int(e, "def"),
                Mdef: Int(e, "mdef"),
                Exp: Int(e, "exp"),
                Gold: Int(e, "gold"),
                DropRate: Dbl(e, "dropRate"),
                Drop: IntList(e, "drop"),
                Speed: Dbl(e, "speed", 1.0),
                Aggro: Int(e, "aggro", 4),
                Grade: Str(e, "grade"),
                ExpBase: Int(e, "expBase")));
        }

        var npcList = new List<MvpNpcDef>();
        foreach (var e in Rows(npcs, "npcs"))
        {
            MvpQuestDef? quest = null;
            if (e.TryGetProperty("quest", out var q) && q.ValueKind == JsonValueKind.Object)
            {
                var reward = q.TryGetProperty("reward", out var r) ? r : default;
                quest = new MvpQuestDef(
                    Id: Int(q, "id"),
                    TargetMonster: Int(q, "target"),
                    Count: Math.Max(1, Int(q, "count", 1)),
                    RewardGold: reward.ValueKind == JsonValueKind.Object ? Int(reward, "gold") : 0,
                    RewardExp: reward.ValueKind == JsonValueKind.Object ? Int(reward, "exp") : 0);
            }

            npcList.Add(new MvpNpcDef(
                Id: e.GetProperty("id").GetInt32(),
                Code: Str(e, "code"),
                Name: Str(e, "name"),
                Kind: Str(e, "kind"),
                Dialog: Str(e, "dialog"),
                Sell: IntList(e, "sell"),
                BuyRatio: Dbl(e, "buy_ratio", 0.35),
                Quest: quest));
        }

        var skillList = new List<MvpSkillDef>();
        foreach (var e in Rows(skills, "skills"))
        {
            skillList.Add(new MvpSkillDef(
                Id: e.GetProperty("id").GetInt32(),
                ClassId: Int(e, "class"),
                Code: Str(e, "code"),
                Name: Str(e, "name"),
                Type: Str(e, "type"),
                Power: Int(e, "power"),
                Mp: Int(e, "mp"),
                Cd: Dbl(e, "cd"),
                Range: Dbl(e, "range"),
                Fx: Str(e, "fx"),
                Effect: DoubleMap(e, "effect")));
        }

        var mapElement = map.RootElement.GetProperty("map");
        var spawns = mapElement.GetProperty("spawns");
        var monsterSpawns = Rows(spawns, "monsters")
            .Select(e => new MvpMonsterSpawn(e.GetProperty("id").GetInt32(), Int(e, "x"), Int(e, "y"), Math.Max(1, Int(e, "count", 1))))
            .ToList();
        var npcSpawns = Rows(spawns, "npcs")
            .Select(e => new MvpNpcSpawn(e.GetProperty("id").GetInt32(), Int(e, "x"), Int(e, "y")))
            .ToList();
        var playerSpawn = spawns.GetProperty("player");

        var legend = new Dictionary<string, int>(StringComparer.Ordinal);
        foreach (var property in mapElement.GetProperty("legend").EnumerateObject())
        {
            legend[property.Name] = property.Value.GetInt32();
        }

        var rows = mapElement.GetProperty("rows").EnumerateArray().Select(r => r.GetString() ?? string.Empty).ToList();

        var mapDef = new MvpMapDef(
            Id: mapElement.GetProperty("id").GetInt32(),
            Code: Str(mapElement, "code"),
            Name: Str(mapElement, "name"),
            TileSize: Int(mapElement, "tileSize", 64),
            Width: Int(mapElement, "width", 1),
            Height: Int(mapElement, "height", 1),
            Tileset: Str(mapElement, "tileset"),
            Legend: legend,
            Rows: rows,
            MonsterSpawns: monsterSpawns,
            NpcSpawns: npcSpawns,
            PlayerX: Int(playerSpawn, "x"),
            PlayerY: Int(playerSpawn, "y"));

        return new MvpSeedBundle(
            Directory: directory,
            Version: Str(classes.RootElement, "version"),
            Classes: classList,
            Items: itemList,
            Monsters: monsterList,
            Npcs: npcList,
            Skills: skillList,
            Map: mapDef,
            World: LoadWorld(directory));
    }

    /// <summary>world.json 이 있으면 읽는다(없으면 null — 6종만 있는 번들도 허용).</summary>
    public static MvpWorldDef? LoadWorld(string directory)
    {
        var path = Path.Combine(directory, "world.json");
        if (!File.Exists(path))
        {
            return null;
        }

        using var doc = JsonDocument.Parse(File.ReadAllText(path));
        var root = doc.RootElement;
        var size = root.GetProperty("size");

        var legend = new Dictionary<int, string>();
        foreach (var property in root.GetProperty("terrainLegend").EnumerateObject())
        {
            legend[int.Parse(property.Name)] = property.Value.GetString() ?? string.Empty;
        }

        var walkable = root.GetProperty("walkable").EnumerateArray().Select(v => v.GetInt32()).ToList();

        var regions = Rows(root, "regions")
            .Select(e =>
            {
                var rect = e.GetProperty("rect");
                return new MvpWorldRegion(
                    Id: Str(e, "id"),
                    Name: Str(e, "name"),
                    X: Int(rect, "x"),
                    Y: Int(rect, "y"),
                    W: Int(rect, "w"),
                    H: Int(rect, "h"),
                    LevelRange: Str(e, "levelRange"),
                    Kind: Str(e, "kind"));
            })
            .ToList();

        var portals = Rows(root, "portals")
            .Select(e =>
            {
                var from = e.GetProperty("from");
                var to = e.GetProperty("to");
                return new MvpWorldPortal(
                    Id: Str(e, "id"),
                    FromMap: Str(from, "map"),
                    FromX: Int(from, "x"),
                    FromY: Int(from, "y"),
                    ToMap: Str(to, "map"),
                    ToX: Int(to, "x"),
                    ToY: Int(to, "y"),
                    Label: Str(e, "label"));
            })
            .ToList();

        var spawns = Rows(root, "spawns")
            .Select(e => new MvpWorldSpawn(Str(e, "kind"), Str(e, "region"), Int(e, "x"), Int(e, "y")))
            .ToList();

        var grid = root.GetProperty("grid").EnumerateArray()
            .Select(row => (IReadOnlyList<int>)row.EnumerateArray().Select(v => v.GetInt32()).ToList())
            .ToList();

        return new MvpWorldDef(
            Id: Str(root, "id"),
            Name: Str(root, "name"),
            TileSize: Int(root, "tileSize", 32),
            Width: Int(size, "w"),
            Height: Int(size, "h"),
            TerrainLegend: legend,
            Walkable: walkable,
            Regions: regions,
            Portals: portals,
            Spawns: spawns,
            Grid: grid);
    }

    /// <summary>
    /// MVP 데이터를 기존 시드 런타임 모델(<see cref="SeedBundle"/>)로 옮긴다.
    /// 이렇게 하면 카탈로그·월드·경험치·경제가 기존 경로 그대로 교체된다.
    /// </summary>
    public static SeedBundle ToLegacyBundle(MvpSeedBundle mvp)
    {
        var classes = mvp.Classes.Select(c => new SeedClass(
            Id: c.Code,
            Name: c.Name,
            Role: c.Role,
            Str: c.Str,
            Spr: c.Int,
            Dex: c.Agi,
            Pow: c.Vit,
            Weapons: new[] { c.Weapon },
            StartingWeapons: Array.Empty<string>(),
            RingSlots: 0,
            ArmorType: c.Role,
            IsExtension: false,
            MinLevel: 1,
            RequiredQuestId: 0)).ToList();

        var classCode = mvp.Classes.ToDictionary(c => c.Id, c => c.Code);

        var items = mvp.Items.Select(i => new SeedItem(
            Code: i.Code,
            Name: i.Name,
            Grade: GradeName(i.Grade),
            Slot: i.Slot,
            RequiredLevel: 1,
            Attack: i.Attack,
            SpiritAttack: i.MagicAttack,
            Defense: i.Defense,
            Price: i.Price,
            SellPrice: Math.Max(1, i.Price / 3),
            MaxStack: i.Equippable ? 1 : i.Stack,
            Classes: i.Classes.Count == 0
                ? Array.Empty<string>()
                : i.Classes.Where(classCode.ContainsKey).Select(id => classCode[id]).ToArray(),
            DropFrom: Array.Empty<string>(),
            RefineCode: "ash_dust",
            RefineQuantity: 1)).ToList();

        var skills = mvp.Skills.Select(s => new SeedSkill(
            Id: s.Id.ToString(),
            ClassId: classCode.TryGetValue(s.ClassId, out var code) ? code : string.Empty,
            Alignment: "neutral",
            UnlockLevel: 1,
            Spirit: 0,
            Honor: 0,
            MpCost: s.Mp,
            CooldownSeconds: s.Cd,
            Kind: LegacySkillKind(s.Type),
            Coefficient: s.Power / 100.0,
            PointCost: 0,
            PrerequisiteSkillId: string.Empty,
            MaxRank: 1,
            RequiredWeaponType: string.Empty)).ToList();

        var itemCode = mvp.Items.ToDictionary(i => i.Id, i => i.Code);

        var monsters = mvp.Monsters.Select((m, index) => new SeedMonster(
            TemplateId: m.Id,
            Key: m.Code,
            Name: m.Name,
            Level: m.Level,
            IsBoss: false,
            AttackType: "melee",
            Hp: m.Hp,
            Attack: m.Atk,
            Defense: m.Def,
            Exp: m.ExperienceReward,
            MapKeys: new[] { mvp.Map.Code },
            DropItemCode: m.Drop.Count > 0 && itemCode.TryGetValue(m.Drop[0], out var drop) ? drop : string.Empty,
            DropChance: m.DropRate,
            SpawnCount: 1,
            RespawnSeconds: 12)).ToList();

        var maps = new List<SeedMap>
        {
            new(
                Id: mvp.Map.Id,
                Key: mvp.Map.Code,
                Name: mvp.World?.Name ?? mvp.Map.Name,
                MinLevel: 1,
                MaxLevel: 60,
                Connections: Array.Empty<string>(),
                SafeZone: true,
                Currency: "gold",
                // 월드 격자(256×192)가 있으면 그것이 실제 이동 격자다(map-plaza 는 마을 상세 배치).
                Width: mvp.World?.Width ?? mvp.Map.Width,
                Height: mvp.World?.Height ?? mvp.Map.Height,
                MonsterKeys: mvp.Monsters.Select(m => m.Code).ToList()),
        };

        // 경험치 곡선: docs/13 §7.1 expToNext(L) = round(60 × L^1.55)
        var curve = new List<SeedLevelRow>();
        var cumulative = 0;
        for (var level = 1; level <= MvpFormulas.LevelCap; level++)
        {
            var toNext = MvpFormulas.ExpToNext(level);
            curve.Add(new SeedLevelRow(level, toNext, cumulative, 3));
            cumulative += toNext;
        }

        // MVP 가격은 시드에 적힌 값 그대로다(장비 ×12 배수 없음).
        var economy = new SeedEconomy(
            ShopPriceMultiplier: 1,
            PotionPriceMultiplier: 1,
            TauFromLevel: 60,
            GoldCurrency: "gold",
            HighCurrency: "gold");

        return new SeedBundle
        {
            Directory = mvp.Directory,
            Classes = classes,
            Items = items,
            Skills = skills,
            Monsters = monsters,
            Maps = maps,
            Curve = curve,
            Economy = economy,
            EnhanceTable = Array.Empty<SeedEnhanceRow>(),
            LevelCap = MvpFormulas.LevelCap,
            BonusPointsPerLevel = 3,
            MaxEnhanceLevel = 20,
            SafeEnhanceUntil = 5,
            BreakEnhanceFrom = 13,
        };
    }

    public static string GradeName(int grade) => grade switch
    {
        <= 1 => "일반",
        2 => "고급",
        3 => "희귀",
        _ => "전설",
    };

    /// <summary>MVP 스킬 type → 기존 SkillDefinition.Kind.</summary>
    public static string LegacySkillKind(string type) => type switch
    {
        "aoe" => "aoe",
        "buff" => "buff",
        "debuff" => "debuff",
        "heal" => "heal",
        _ => "attack",
    };

    /// <summary>몬스터 드롭·감각 값을 담은 월드 템플릿(서버 전용 확장).</summary>
    public static IReadOnlyList<MonsterTemplate> ToMonsterTemplates(MvpSeedBundle mvp)
    {
        var itemCode = mvp.Items.ToDictionary(i => i.Id, i => i.Code);
        return mvp.Monsters.Select(m => new MonsterTemplate(
            TemplateId: m.Id,
            Name: m.Name,
            Level: m.Level,
            MaxHp: m.Hp,
            Attack: m.Atk,
            Defense: m.Def,
            ExpReward: m.ExperienceReward,
            GoldReward: m.Gold,
            DropItemCode: m.Drop.Count > 0 && itemCode.TryGetValue(m.Drop[0], out var drop) ? drop : string.Empty,
            DropChance: m.DropRate,
            SpawnCount: mvp.Map.MonsterSpawns.Where(s => s.MonsterId == m.Id).Sum(s => s.Count) is var count && count > 0 ? count : 1,
            RespawnSeconds: 12,
            AggroRadius: m.Aggro,
            AttackIntervalSeconds: 2.5,
            // 등급은 경험치·골드 배수에만 쓴다. 보스 AI(범위 공격)까지 켜는 것은 이번 범위 밖이라
            // IsBoss 는 지금처럼 false 로 둔다(별도 판단 필요).
            IsBoss: false,
            Key: m.Code,
            SpawnMapKeys: new[] { mvp.Map.Code },
            MagicDefense: m.Mdef,
            MoveSpeed: m.Speed,
            DropItemCodes: m.Drop.Where(itemCode.ContainsKey).Select(id => itemCode[id]).ToList())).ToList();
    }

    private static JsonDocument Read(string directory, string file)
    {
        var path = Path.Combine(directory, file);
        if (!File.Exists(path))
        {
            throw new FileNotFoundException($"MVP 시드 파일이 없습니다: {path}", path);
        }

        return JsonDocument.Parse(File.ReadAllText(path));
    }

    private static IEnumerable<JsonElement> Rows(JsonDocument doc, string name) => Rows(doc.RootElement, name);

    private static IEnumerable<JsonElement> Rows(JsonElement element, string name)
    {
        if (!element.TryGetProperty(name, out var array) || array.ValueKind != JsonValueKind.Array)
        {
            return Enumerable.Empty<JsonElement>();
        }

        return array.EnumerateArray().ToList();
    }

    private static string Str(JsonElement element, string name) =>
        element.ValueKind == JsonValueKind.Object && element.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.String
            ? value.GetString() ?? string.Empty
            : string.Empty;

    private static int Int(JsonElement element, string name, int fallback = 0) =>
        element.ValueKind == JsonValueKind.Object && element.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.Number
            ? value.GetInt32()
            : fallback;

    private static double Dbl(JsonElement element, string name, double fallback = 0) =>
        element.ValueKind == JsonValueKind.Object && element.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.Number
            ? value.GetDouble()
            : fallback;

    private static IReadOnlyList<int> IntList(JsonElement element, string name)
    {
        if (!element.TryGetProperty(name, out var array) || array.ValueKind != JsonValueKind.Array)
        {
            return Array.Empty<int>();
        }

        return array.EnumerateArray()
            .Where(v => v.ValueKind == JsonValueKind.Number)
            .Select(v => v.GetInt32())
            .ToList();
    }

    private static IReadOnlyDictionary<string, int> IntMap(JsonElement element, string name)
    {
        var map = new Dictionary<string, int>(StringComparer.OrdinalIgnoreCase);
        if (element.TryGetProperty(name, out var obj) && obj.ValueKind == JsonValueKind.Object)
        {
            foreach (var property in obj.EnumerateObject())
            {
                if (property.Value.ValueKind == JsonValueKind.Number)
                {
                    map[property.Name] = property.Value.GetInt32();
                }
            }
        }

        return map;
    }

    private static IReadOnlyDictionary<string, double> DoubleMap(JsonElement element, string name)
    {
        var map = new Dictionary<string, double>(StringComparer.OrdinalIgnoreCase);
        if (element.TryGetProperty(name, out var obj) && obj.ValueKind == JsonValueKind.Object)
        {
            foreach (var property in obj.EnumerateObject())
            {
                if (property.Value.ValueKind == JsonValueKind.Number)
                {
                    map[property.Name] = property.Value.GetDouble();
                }
            }
        }

        return map;
    }
}
