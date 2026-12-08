using RedmoonM.Protocol.Messages;

namespace RedmoonM.Server.Catalogs;

/// <summary>One item definition (catalog row). Values come from seed/items.json unless noted.</summary>
public sealed record ItemDefinition(
    string Code,
    string Name,
    byte Kind,
    string Slot,
    string Category,
    int RequiredLevel,
    int Attack,
    int Defense,
    int Price,
    string Grade,
    int MaxStack,
    string[] Classes)
{
    public bool Stackable => MaxStack > 1;

    public bool Equippable => Kind is ItemKinds.Weapon or ItemKinds.Armor;

    /// <summary>Shop sell price: a third of the buy price, at least 1 (design value).</summary>
    public int SellPrice => Price <= 0 ? Math.Max(1, Attack + Defense) : Math.Max(1, Price / 3);

    public bool UsableBy(string classId) =>
        Classes.Length == 0 || Classes.Contains("all", StringComparer.OrdinalIgnoreCase) ||
        Classes.Contains(classId, StringComparer.OrdinalIgnoreCase);

    /// <summary>Equip slots this item may occupy: rings can go to either finger.</summary>
    public IReadOnlyList<string> SlotCandidates => Slot switch
    {
        "ring" => new[] { EquipSlots.Ring1, EquipSlots.Ring2 },
        "weapon" => new[] { EquipSlots.Weapon },
        _ => new[] { Slot },
    };
}

/// <summary>One skill from seed/skills.json.</summary>
public sealed record SkillDefinition(
    string Id,
    string ClassId,
    string Name,
    string Kind,
    string Alignment,
    int UnlockLevel,
    int MpCost,
    int CooldownSeconds,
    double Coefficient,
    int RequiredSpirit,
    int RequiredHonor,
    string PrerequisiteSkillId = "",
    int PointCost = 0,
    int MaxRank = 1)
{
    public byte KindCode => SkillKinds.FromName(Kind);

    public bool IsHeal => Kind is "heal";

    public bool IsBuff => Kind is "buff";

    public bool IsDebuff => Kind is "debuff";

    public bool IsArea => Kind is "aoe" or "ultimate";

    public bool HasPrerequisite => PrerequisiteSkillId.Length > 0;

    public bool IsDamage => Kind is "attack" or "aoe" or "ultimate";
}

/// <summary>One row of the +1..+20 probability table (seed/items.json design.enhancement).</summary>
public sealed record EnhanceStep(int Level, int SuccessRate, int BreakRate, string FailEffect);

/// <summary>What an enhancement attempt did.</summary>
public sealed record EnhanceOutcome(bool Success, bool Destroyed, bool Downgraded, int Roll)
{
    public string Describe => Success ? "성공" : Destroyed ? "파괴" : Downgraded ? "하락" : "유지";
}

/// <summary>
/// Item catalog. The gear list is generated from seed/items.json (<c>CatalogData.g.cs</c>); the
/// consumables and materials below are this server's own design, because the seed only carries gear.
/// </summary>
public static class ItemCatalog
{
    /// <summary>Server-only additions: consumables, crafting materials, quest items.</summary>
    public static readonly IReadOnlyList<ItemDefinition> Basics = new List<ItemDefinition>
    {
        new("field_ration", "비상 식량", ItemKinds.Consume, "", "consume", 1, 0, 0, 40, "일반", 20, new[] { "all" }),
        new("moon_shard", "달빛 조각", ItemKinds.Material, "", "material", 1, 0, 0, 25, "일반", 99, new[] { "all" }),
        new("spirit_stone", "영혼석", ItemKinds.Quest, "", "quest", 1, 0, 0, 0, "일반", 99, new[] { "all" }),
        new("ash_dust", "잿가루", ItemKinds.Material, "", "material", 1, 0, 0, 12, "일반", 99, new[] { "all" }),
        new("tide_shard", "물빛 조각", ItemKinds.Material, "", "material", 1, 0, 0, 60, "고급", 99, new[] { "all" }),
    };

    private static volatile Snapshot _snapshot = Build(CatalogData.Items);

    private sealed record Snapshot(IReadOnlyList<ItemDefinition> Gear, IReadOnlyList<ItemDefinition> All, Dictionary<string, ItemDefinition> ByCode);

    private static Snapshot Build(IEnumerable<ItemDefinition> gear)
    {
        var gearList = gear.ToList();
        var all = gearList.Concat(Basics).ToList();
        return new Snapshot(gearList, all, all.ToDictionary(i => i.Code, i => i, StringComparer.OrdinalIgnoreCase));
    }

    /// <summary>Swaps the gear list (used by //reload items). Basics stay fixed.</summary>
    public static void Replace(IEnumerable<ItemDefinition> gear) => _snapshot = Build(gear);

    public static IReadOnlyList<ItemDefinition> All => _snapshot.All;

    /// <summary>Catalog rows shaped for the persistence layer (the host seeds the database with this).</summary>
    public static IReadOnlyList<Persistence.Entities.Item> ToItemRows() =>
        All.Select(d => new Persistence.Entities.Item
        {
            Code = d.Code,
            Name = d.Name,
            Kind = d.Kind,
            Attack = d.Attack,
            Defense = d.Defense,
            MaxStack = Math.Max(1, d.MaxStack),
            SellPrice = d.SellPrice,
            Description = $"{d.Grade} · 필요 레벨 {d.RequiredLevel}",
        }).ToList();

    public static IReadOnlyList<ItemDefinition> Gear => _snapshot.Gear;

    private static Dictionary<string, ItemDefinition> ByCode => _snapshot.ByCode;

    public static ItemDefinition? Find(string? code) =>
        code is not null && ByCode.TryGetValue(code, out var item) ? item : null;

    /// <summary>Stock of a shop: everything with a buy price, gear filtered by class.</summary>
    public static IReadOnlyList<ItemDefinition> ShopStock(string classId, int maxLevel) =>
        _snapshot.All
            .Where(i => i.Price > 0 && i.RequiredLevel <= maxLevel && i.UsableBy(classId))
            .OrderBy(i => i.RequiredLevel)
            .ThenBy(i => i.Price)
            .ToList();

    /// <summary>Break-down output: one material per grade (design table).</summary>
    public static (string Code, int Quantity) RefineOutput(ItemDefinition item) => item.Grade switch
    {
        "고급" => ("ash_dust", 3),
        "희귀" => ("tide_shard", 2),
        "전설" => ("tide_shard", 3),
        "성장" => ("tide_shard", 4),
        _ => ("ash_dust", 1),
    };

    /// <summary>Gold cost of an enhancement attempt at the item's current level (design value).</summary>
    public static long EnhanceCost(ItemDefinition item, int currentLevel)
    {
        var baseCost = item.Price > 0 ? item.Price * 0.25 : (item.Attack + item.Defense) * 4.0;
        return Math.Max(50, (long)Math.Round(baseCost + currentLevel * currentLevel * 60.0));
    }
}

/// <summary>Skill catalog generated from seed/skills.json.</summary>
public static class SkillCatalog
{
    private static volatile Snapshot _snapshot = Build(CatalogData.Skills);

    private sealed record Snapshot(IReadOnlyList<SkillDefinition> Skills, Dictionary<string, SkillDefinition> ById);

    private static Snapshot Build(IEnumerable<SkillDefinition> skills)
    {
        var list = skills.ToList();
        return new Snapshot(list, list.ToDictionary(s => s.Id, s => s, StringComparer.OrdinalIgnoreCase));
    }

    /// <summary>Swaps the skill list (used by //reload skills).</summary>
    public static void Replace(IEnumerable<SkillDefinition> skills) => _snapshot = Build(skills);

    public static IReadOnlyList<SkillDefinition> All => _snapshot.Skills;

    public static SkillDefinition? Find(string? id) =>
        id is not null && _snapshot.ById.TryGetValue(id, out var skill) ? skill : null;

    /// <summary>Skills available to a class, ordered by unlock level.</summary>
    public static IReadOnlyList<SkillDefinition> ForClass(string classId) =>
        _snapshot.Skills
            .Where(s => string.Equals(s.ClassId, classId, StringComparison.OrdinalIgnoreCase))
            .OrderBy(s => s.UnlockLevel)
            .ThenBy(s => s.Alignment)
            .ToList();
}

/// <summary>The +1..+20 table and its roll rules.</summary>
public static class EnhancementTable
{
    public const int MaxLevel = 20;
    public const int SafeUntil = 5;
    public const int BreakFrom = 13;

    private static volatile IReadOnlyList<EnhanceStep> _steps = CatalogData.EnhanceSteps;

    public static IReadOnlyList<EnhanceStep> Steps => _steps;

    /// <summary>seed 의 강화표로 교체한다(시드 로더·//reload).</summary>
    public static void Replace(IEnumerable<EnhanceStep> steps)
    {
        var list = steps.OrderBy(s => s.Level).ToList();
        if (list.Count > 0)
        {
            _steps = list;
        }
    }

    public static EnhanceStep Step(int level)
    {
        var clamped = Math.Clamp(level, 1, MaxLevel);
        return Steps.First(s => s.Level == clamped);
    }

    /// <summary>
    /// Rolls one attempt. <paramref name="nextLevel"/> is the level being attempted (+1 .. +20).
    /// Success window first, then the destruction window, then the fail effect.
    /// </summary>
    public static EnhanceOutcome Roll(int nextLevel, IRandom random)
    {
        var step = Step(nextLevel);
        var roll = random.Next(0, 100);

        if (roll < step.SuccessRate)
        {
            return new EnhanceOutcome(true, false, false, roll);
        }

        if (step.BreakRate > 0 && roll < step.SuccessRate + step.BreakRate)
        {
            return new EnhanceOutcome(false, true, false, roll);
        }

        var downgrade = step.FailEffect == "하락" && nextLevel > 1;
        return new EnhanceOutcome(false, false, downgrade, roll);
    }
}

/// <summary>Playable classes: seed/classes.json growth values, own design for the derived formulas.</summary>
public sealed record ClassDefinition(
    byte Id,
    string ClassId,
    string Name,
    string Role,
    string ArmorType,
    int RingSlots,
    string[] Weapons,
    bool IsExtension = false,
    int MinLevel = 1,
    int RequiredQuestId = 0,
    string[]? StartingWeaponCodes = null)
{
    /// <summary>seed classes.json startingWeapons 의 아이템 코드.</summary>
    public IReadOnlyList<string> StartingWeapons => StartingWeaponCodes ?? Array.Empty<string>();
}

public static class ClassCatalog
{
    private static IReadOnlyList<ClassDefinition> _all = new List<ClassDefinition>
    {
        new(0, "pikeman", "창병", "근접 딜탱", "heavy", 0, new[] { "spear" }),
        new(1, "swordsman", "검사", "근접 딜러", "heavy", 0, new[] { "sword" }),
        new(2, "gunner", "총잡이", "원거리 딜러", "medium", 0, new[] { "gun", "heavy_gun" }),
        new(3, "archer", "궁수", "원거리 민첩형", "light", 0, new[] { "bow", "wand" }),
        new(4, "invoker", "술사", "정신형 서포터·힐러", "robe", 3, new[] { "ring" }),
        new(5, "shaman", "주술사", "정신형 서포터·디버퍼", "robe", 1, new[] { "sword", "gun", "wand", "ring" }),
    };

    public static IReadOnlyList<ClassDefinition> All => _all;

    /// <summary>seed/classes.json 의 9계보(기본 6 + 확장 3)로 교체한다.</summary>
    public static void Replace(IEnumerable<ClassDefinition> classes)
    {
        var list = classes.OrderBy(c => c.Id).ToList();
        if (list.Count > 0)
        {
            _all = list;
        }
    }

    public static ClassDefinition ById(byte id) =>
        All.FirstOrDefault(c => c.Id == id) ?? All[0];

    public static ClassDefinition? ByClassId(string? classId) =>
        All.FirstOrDefault(c => string.Equals(c.ClassId, classId, StringComparison.OrdinalIgnoreCase));

    public static bool IsValid(byte id) => All.Any(c => c.Id == id);
}
