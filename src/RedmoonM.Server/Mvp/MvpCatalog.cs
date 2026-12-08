using RedmoonM.Server.Seeding;
using RedmoonM.Server.World;

namespace RedmoonM.Server.Mvp;

/// <summary>MVP 스탯 파생 결과. 공식(docs/13 §7)에 넣는 값들이다.</summary>
public readonly record struct MvpDerivedStats(
    int MaxHp,
    int MaxMp,
    int Attack,
    int MagicAttack,
    int Defense,
    int MagicDefense,
    int Accuracy,
    int Evasion);

/// <summary>월드 스폰 계획: map-plaza.json 의 좌표를 그대로 쓴다.</summary>
public sealed record MvpSpawnPlan(
    int MapId,
    IReadOnlyList<MvpMonsterSpawn> Monsters,
    IReadOnlyList<MvpNpcSpawn> Npcs,
    int PlayerX,
    int PlayerY,
    string RegionId = "",
    int LocalWidth = 0,
    int LocalHeight = 0)
{
    public static MvpSpawnPlan? Empty { get; } = null;
}

/// <summary>
/// seed-mvp 로딩 결과의 런타임 카탈로그. 숫자 id 로 조회하고, 기존 카탈로그(문자 코드)와의
/// 변환은 <see cref="ToItemDefinitions"/>·<see cref="ToSkillDefinitions"/> 등이 맡는다.
/// </summary>
public sealed class MvpCatalog
{
    private readonly Dictionary<int, MvpClassDef> _classById;
    private readonly Dictionary<string, MvpClassDef> _classByCode;
    private readonly Dictionary<int, MvpItemDef> _itemById;
    private readonly Dictionary<string, MvpItemDef> _itemByCode;
    private readonly Dictionary<int, MvpMonsterDef> _monsterById;
    private readonly Dictionary<int, MvpNpcDef> _npcById;
    private readonly Dictionary<int, MvpSkillDef> _skillById;
    private readonly Dictionary<int, MvpQuestDef> _questById;

    public MvpCatalog(MvpSeedBundle bundle)
    {
        Bundle = bundle;
        _classById = bundle.Classes.ToDictionary(c => c.Id);
        _classByCode = bundle.Classes.ToDictionary(c => c.Code, StringComparer.OrdinalIgnoreCase);
        _itemById = bundle.Items.ToDictionary(i => i.Id);
        _itemByCode = bundle.Items.ToDictionary(i => i.Code, StringComparer.OrdinalIgnoreCase);
        _monsterById = bundle.Monsters.ToDictionary(m => m.Id);
        _npcById = bundle.Npcs.ToDictionary(n => n.Id);
        _skillById = bundle.Skills.ToDictionary(s => s.Id);
        _questById = bundle.Npcs.Where(n => n.Quest is not null).ToDictionary(n => n.Quest!.Id, n => n.Quest!);

        SpawnPlan = new MvpSpawnPlan(bundle.Map.Id, bundle.Map.MonsterSpawns, bundle.Map.NpcSpawns, bundle.Map.PlayerX, bundle.Map.PlayerY,
            bundle.Map.Code, bundle.Map.Width, bundle.Map.Height);
        MonsterTemplates = MvpSeedLoader.ToMonsterTemplates(bundle);
        World = bundle.World is null ? null : new RedmoonM.Server.World.MvpWorld(bundle.World);
    }

    public MvpSeedBundle Bundle { get; }

    public IReadOnlyList<MvpClassDef> Classes => Bundle.Classes;

    public IReadOnlyList<MvpItemDef> Items => Bundle.Items;

    public IReadOnlyList<MvpMonsterDef> Monsters => Bundle.Monsters;

    public IReadOnlyList<MvpNpcDef> Npcs => Bundle.Npcs;

    public IReadOnlyList<MvpSkillDef> Skills => Bundle.Skills;

    public MvpMapDef Map => Bundle.Map;

    public MvpSpawnPlan SpawnPlan { get; }

    /// <summary>world.json(256×192 대륙) 런타임 — 이동 판정·지역·포털·마을 스폰(docs/23).</summary>
    public RedmoonM.Server.World.MvpWorld? World { get; }

    /// <summary>
    /// 플레이어 시작 좌표: world.json 의 시작 마을 스폰(dawn_plaza 128,140).
    /// 월드 격자가 없는 번들(map-plaza 만 있는 반복 테스트)은 map-plaza 시작 타일을 쓴다.
    /// </summary>
    public (int X, int Y) PlayerSpawn =>
        World?.SpawnFor(Map.Code) ?? (Map.PlayerX, Map.PlayerY);

    public IReadOnlyList<MonsterTemplate> MonsterTemplates { get; }

    // ---------------------------------------------------------------- 조회

    public MvpClassDef? Class(int id) => _classById.TryGetValue(id, out var value) ? value : null;

    public MvpClassDef? ClassByCode(string code) => _classByCode.TryGetValue(code, out var value) ? value : null;

    public MvpItemDef? Item(int id) => _itemById.TryGetValue(id, out var value) ? value : null;

    public MvpItemDef? ItemByCode(string code) => _itemByCode.TryGetValue(code, out var value) ? value : null;

    public MvpMonsterDef? Monster(int id) => _monsterById.TryGetValue(id, out var value) ? value : null;

    public MvpNpcDef? Npc(int id) => _npcById.TryGetValue(id, out var value) ? value : null;

    public MvpSkillDef? Skill(int id) => _skillById.TryGetValue(id, out var value) ? value : null;

    public MvpQuestDef? Quest(int id) => _questById.TryGetValue(id, out var value) ? value : null;

    /// <summary>퀘스트를 주는 NPC.</summary>
    public MvpNpcDef? QuestGiver(int questId) =>
        Bundle.Npcs.FirstOrDefault(n => n.Quest is not null && n.Quest.Id == questId);

    /// <summary>클래스별 스킬 3개.</summary>
    public IReadOnlyList<MvpSkillDef> SkillsFor(int classId) =>
        Bundle.Skills.Where(s => s.ClassId == classId).OrderBy(s => s.Id).ToList();

    // ---------------------------------------------------------------- 규칙(docs/13 §7, seed-mvp)

    /// <summary>직업 제한: 아이템 classes 배열에 없으면 쓸 수 없다(E20).</summary>
    public bool CanUseItem(int itemId, int classId)
    {
        var item = Item(itemId);
        return item is not null && (item.Classes.Count == 0 || item.Classes.Contains(classId));
    }

    /// <summary>스킬은 자기 직업 것만(E20).</summary>
    public bool CanUseSkill(int skillId, int classId)
    {
        var skill = Skill(skillId);
        return skill is not null && skill.ClassId == classId;
    }

    /// <summary>상점이 파는 아이템인지(상인 NPC sell 목록).</summary>
    public bool IsShopItem(int itemId) =>
        Bundle.Npcs.Any(n => n.Sell.Contains(itemId));

    /// <summary>상인 NPC 한 명의 판매 목록.</summary>
    public IReadOnlyList<(MvpNpcDef Npc, MvpItemDef Item, int Price, int SellPrice)> ShopStock(MvpNpcDef npc) =>
        npc.Sell
            .Select(Item)
            .Where(item => item is not null)
            .Select(item => (npc, item!, item!.Price, SellPrice(item!, npc.BuyRatio)))
            .ToList();

    /// <summary>판매가 = price × buy_ratio(기본 0.35), 최소 1.</summary>
    public static int SellPrice(MvpItemDef item, double buyRatio = 0.35) =>
        item.Price <= 0 ? 0 : Math.Max(1, (int)Math.Round(item.Price * buyRatio, MidpointRounding.AwayFromZero));

    /// <summary>
    /// 스탯 파생. 2026-12-09: 정본 <c>classes.json</c> 의 <c>base.atk·matk·def·mdef</c> 와
    /// <c>growth.matk</c>·<c>growth.mdef</c> 를 그대로 소비한다(이전에는 str·int·vit 기반 임시식).
    /// 정확도·회피는 정본에 값이 없어 서버 설계(50 + agi×2 + L, 30 + agi×2)를 유지한다.
    /// </summary>
    public static MvpDerivedStats Derive(MvpClassDef cls, int level, int gearAttack = 0, int gearMagic = 0, int gearDefense = 0, int gearMagicDefense = 0)
    {
        var steps = Math.Max(0, level - 1);
        var maxHp = cls.Hp + cls.GrowthHp * steps;
        var maxMp = cls.Mp + cls.GrowthMp * steps;
        var attack = Round(cls.BaseAtk + cls.GrowthAtk * steps) + gearAttack;
        var magic = Round(cls.BaseMatk + cls.GrowthMatk * steps) + gearMagic;
        var defense = Round(cls.BaseDef + cls.GrowthDef * steps) + gearDefense;
        var magicDefense = Round(cls.BaseMdef + cls.GrowthMdef * steps) + gearMagicDefense;

        return new MvpDerivedStats(
            MaxHp: Math.Max(1, maxHp),
            MaxMp: Math.Max(0, maxMp),
            Attack: Math.Max(1, attack),
            MagicAttack: Math.Max(1, magic),
            Defense: Math.Max(0, defense),
            MagicDefense: Math.Max(0, magicDefense),
            Accuracy: 50 + cls.Agi * 2 + level,
            Evasion: 30 + cls.Agi * 2);
    }

    private static int Round(double value) => (int)Math.Round(value, MidpointRounding.AwayFromZero);

    // ---------------------------------------------------------------- 기존 런타임 모델로 변환

    public IReadOnlyList<Catalogs.ItemDefinition> ToItemDefinitions() =>
        Bundle.Items.Select(i => new Catalogs.ItemDefinition(
            Code: i.Code,
            Name: i.Name,
            Kind: i.KindCode,
            Slot: i.EquipSlot,
            Category: i.Kind,
            RequiredLevel: 1,
            Attack: i.Attack + i.MagicAttack,
            Defense: i.Defense,
            Price: i.Price,
            Grade: MvpSeedLoader.GradeName(i.Grade),
            MaxStack: i.Equippable ? 1 : i.Stack,
            Classes: i.Classes.Count == 0
                ? Array.Empty<string>()
                : i.Classes.Select(id => Class(id)?.Code ?? string.Empty).Where(code => code.Length > 0).ToArray())).ToList();

    public IReadOnlyList<Catalogs.SkillDefinition> ToSkillDefinitions() =>
        Bundle.Skills.Select(s => new Catalogs.SkillDefinition(
            Id: s.Id.ToString(),
            ClassId: Class(s.ClassId)?.Code ?? string.Empty,
            Name: s.Name,
            Kind: MvpSeedLoader.LegacySkillKind(s.Type),
            Alignment: "neutral",
            UnlockLevel: 1,
            MpCost: s.Mp,
            CooldownSeconds: (int)Math.Round(s.Cd),
            Coefficient: s.Power / 100.0,
            RequiredSpirit: 0,
            RequiredHonor: 0)).ToList();

    public IReadOnlyList<Catalogs.ClassDefinition> ToClassDefinitions() =>
        Bundle.Classes.Select(c => new Catalogs.ClassDefinition(
            Id: (byte)c.Id,
            ClassId: c.Code,
            Name: c.Name,
            Role: c.Role,
            ArmorType: "mvp",
            RingSlots: 0,
            Weapons: new[] { c.Weapon })).ToList();

    public IReadOnlyList<MapDefinition> ToMaps() =>
        new List<MapDefinition>
        {
            new(
                Id: Map.Id,
                Name: World?.Def.Name ?? Map.Name,
                Width: World?.Width ?? Map.Width,
                Height: World?.Height ?? Map.Height,
                Key: Map.Code,
                MinLevel: 1,
                MaxLevel: 60,
                SafeZone: true,
                Currency: "gold",
                Connections: Array.Empty<int>(),
                MonsterKeys: Monsters.Select(m => m.Code).ToList()),
        };

    // ---------------------------------------------------------------- 매칭 게이트용 덤프

    public MvpCatalogDump Dump() => new(
        Profile: MvpSeedLoader.Profile,
        Version: Bundle.Version,
        Classes: Bundle.Classes.Select(c => new MvpCatalogEntry(c.Id, c.Code, c.Name)).ToList(),
        Items: Bundle.Items.Select(i => new MvpCatalogEntry(i.Id, i.Code, i.Name)).ToList(),
        Monsters: Bundle.Monsters.Select(m => new MvpCatalogEntry(m.Id, m.Code, m.Name)).ToList(),
        Npcs: Bundle.Npcs.Select(n => new MvpCatalogEntry(n.Id, n.Code, n.Name)).ToList(),
        Skills: Bundle.Skills.Select(s => new MvpCatalogEntry(s.Id, s.Code, s.Name)).ToList(),
        Maps: new List<MvpCatalogEntry> { new(Map.Id, Map.Code, Map.Name) },
        Spawns: new MvpCatalogSpawns(
            Monsters: Bundle.Map.MonsterSpawns.Sum(s => s.Count),
            Npcs: Bundle.Map.NpcSpawns.Count,
            PlayerX: Bundle.Map.PlayerX,
            PlayerY: Bundle.Map.PlayerY),
        Formulas: new Dictionary<string, string>(StringComparer.Ordinal)
        {
            ["expToNext"] = "round(60 * L^1.55)",
            ["physical"] = "max(1, atk * power/100 * (1 - def/(def+120)) * rand(0.9,1.1))",
            ["magic"] = "max(1, matk * power/100 * (1 - mdef/(mdef+140)) * rand(0.9,1.1))",
            ["attackSpeed"] = "baseAtkSpeed * 1.2",
            ["critical"] = "min(0.35, agi/400) * 1.5",
            ["gold"] = "gold * rand(0.8,1.2) (elite x1.8, boss x4.0)",
            ["shopSell"] = "price * buy_ratio(0.35)",
        });
}

public sealed record MvpCatalogEntry(int Id, string Code, string Name);

public sealed record MvpCatalogSpawns(int Monsters, int Npcs, int PlayerX, int PlayerY);

/// <summary>--dump-catalog JSON. 게이트가 이 파일과 seed-mvp ID 집합을 대조한다.</summary>
public sealed record MvpCatalogDump(
    string Profile,
    string Version,
    IReadOnlyList<MvpCatalogEntry> Classes,
    IReadOnlyList<MvpCatalogEntry> Items,
    IReadOnlyList<MvpCatalogEntry> Monsters,
    IReadOnlyList<MvpCatalogEntry> Npcs,
    IReadOnlyList<MvpCatalogEntry> Skills,
    IReadOnlyList<MvpCatalogEntry> Maps,
    MvpCatalogSpawns Spawns,
    IReadOnlyDictionary<string, string> Formulas)
{
    public MvpCatalogCounts Counts => new(
        Classes.Count, Items.Count, Monsters.Count, Npcs.Count, Skills.Count, Maps.Count);

    public static string ToJson(MvpCatalogDump dump, bool indented = true) =>
        System.Text.Json.JsonSerializer.Serialize(dump, new System.Text.Json.JsonSerializerOptions
        {
            WriteIndented = indented,
            PropertyNamingPolicy = System.Text.Json.JsonNamingPolicy.CamelCase,
            Encoder = System.Text.Encodings.Web.JavaScriptEncoder.UnsafeRelaxedJsonEscaping,
        });
}

public sealed record MvpCatalogCounts(int Classes, int Items, int Monsters, int Npcs, int Skills, int Maps);
