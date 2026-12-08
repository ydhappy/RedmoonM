using RedmoonM.Protocol.Messages;
using RedmoonM.Server.Catalogs;
using RedmoonM.Server.World;

namespace RedmoonM.Server.Seeding;

/// <summary>직업 해금 규칙: 기본 6계보는 개방, 확장 3계보는 레벨/전직 퀘스트 조건.</summary>
public sealed record ClassUnlock(bool IsExtension, int MinLevel, int RequiredQuestId);

public sealed record ClassDefinition2(byte Id, string ClassId, string Name, string Role, string ArmorType, ClassUnlock Unlock, string[] Weapons, int RingSlots, int Str, int Spr, int Dex, int Pow);

/// <summary>
/// seed 를 런타임 카탈로그로 옮긴 결과. 서버는 이 객체 하나만 보고 동작하며, 시드와 어긋나면
/// 매칭 테스트(`SeedMatchTests`)가 실패한다.
/// </summary>
public sealed class SeedRuntime
{
    public SeedRuntime(SeedBundle bundle)
    {
        Bundle = bundle;
        Items = bundle.Items.Select(i => new ItemDefinition(
            Code: i.Code,
            Name: i.Name,
            Kind: KindOf(i),
            Slot: SlotOf(i.Slot),
            Category: i.Slot.StartsWith("weapon", StringComparison.Ordinal) ? "weapon"
                : i.Slot.StartsWith("armor", StringComparison.Ordinal) ? "armor"
                : "accessory",
            RequiredLevel: Math.Max(1, i.RequiredLevel),
            Attack: i.Attack + i.SpiritAttack,
            Defense: i.Defense,
            Price: i.Price,
            Grade: i.Grade,
            MaxStack: i.MaxStack,
            Classes: i.Classes.ToArray())).ToList();

        Skills = bundle.Skills.Select(s => new SkillDefinition(
            s.Id,
            s.ClassId,
            s.Id,
            s.Kind.Length > 0 ? s.Kind : KindOfSkill(s.Id),
            s.Alignment,
            s.UnlockLevel,
            s.MpCost,
            (int)Math.Max(0, Math.Round(s.CooldownSeconds)),
            s.Coefficient > 0 ? s.Coefficient : 1.0,
            s.Spirit,
            s.Honor,
            s.PrerequisiteSkillId,
            s.PointCost,
            s.MaxRank)).ToList();

        Classes = bundle.Classes.Select((c, index) => new ClassDefinition2(
            Id: (byte)index,
            ClassId: c.Id,
            Name: c.Name,
            Role: c.Role,
            ArmorType: c.ArmorType,
            Unlock: new ClassUnlock(c.IsExtension, Math.Max(1, c.MinLevel), c.RequiredQuestId),
            Weapons: c.Weapons.ToArray(),
            RingSlots: c.RingSlots,
            Str: c.Str,
            Spr: c.Spr,
            Dex: c.Dex,
            Pow: c.Pow)).ToList();

        MonsterTemplates = bundle.Monsters.Select(m => new MonsterTemplate(
            TemplateId: m.TemplateId,
            Name: m.Name,
            Level: m.Level,
            MaxHp: m.Hp,
            Attack: m.Attack,
            Defense: m.Defense,
            ExpReward: m.Exp,
            GoldReward: GoldFor(m.Level),
            DropItemCode: m.DropItemCode,
            DropChance: m.DropChance,
            SpawnCount: m.SpawnCount,
            RespawnSeconds: m.RespawnSeconds,
            AggroRadius: m.IsBoss ? 9 : 6,
            AttackIntervalSeconds: m.IsBoss ? 3.0 : 2.5,
            IsBoss: m.IsBoss,
            SpawnGroupId: m.IsBoss ? 1 : 0,
            BossAoeRadius: 4,
            BossAoeIntervalSeconds: 9.0,
            Key: m.Key,
            SpawnMapKeys: m.MapKeys)).ToList();

        Maps = bundle.Maps.Select(m => new MapDefinition(
            Id: m.Id,
            Name: m.Name,
            Width: m.Width,
            Height: m.Height,
            Key: m.Key,
            MinLevel: m.MinLevel,
            MaxLevel: m.MaxLevel,
            SafeZone: m.SafeZone,
            Currency: m.Currency,
            Connections: m.Connections.Select(k => bundle.Maps.FirstOrDefault(x => x.Key == k)?.Id ?? 0).Where(id => id > 0).ToList(),
            MonsterKeys: m.MonsterKeys.ToList())).ToList();

        ExpCurve = new ExpCurve(bundle.Curve, bundle.LevelCap);
        Economy = new EconomyRules(bundle.Economy, bundle.Maps);
    }

    public SeedBundle Bundle { get; }

    public IReadOnlyList<ItemDefinition> Items { get; }

    public IReadOnlyList<SkillDefinition> Skills { get; }

    public IReadOnlyList<ClassDefinition2> Classes { get; }

    public IReadOnlyList<MonsterTemplate> MonsterTemplates { get; }

    public IReadOnlyList<MapDefinition> Maps { get; }

    public ExpCurve ExpCurve { get; }

    public EconomyRules Economy { get; }

    /// <summary>몬스터 처치 골드: round5(level² × 0.8 + 10) (seed/drops.json gold_rule).</summary>
    public static int GoldFor(int level)
    {
        var raw = level * level * 0.8 + 10;
        return (int)(Math.Round(raw / 5.0, MidpointRounding.AwayFromZero) * 5);
    }

    private static byte KindOf(SeedItem item) =>
        item.Slot.StartsWith("weapon", StringComparison.Ordinal) ? ItemKinds.Weapon
        : item.Slot.StartsWith("armor", StringComparison.Ordinal) || item.Slot.StartsWith("accessory", StringComparison.Ordinal) ? ItemKinds.Armor
        : ItemKinds.Material;

    /// <summary>"weapon:ring" 은 무기 칸에 끼는 반지형 무기다(반지 슬롯 2개 규칙과 별개).</summary>
    /// <summary>
    /// seed 의 "weapon:spear" / "armor:chest" / "accessory:ring" 표기를 장비 칸으로 바꾼다.
    /// 무기는 종류와 무관하게 무기 칸 하나이고, 반지형 무기(weapon:ring)도 무기 칸을 쓴다.
    /// </summary>
    private static string SlotOf(string slot)
    {
        if (slot.Length == 0)
        {
            return string.Empty;
        }

        var parts = slot.Split(':');
        if (parts.Length != 2)
        {
            return slot;
        }

        return parts[0] switch
        {
            "weapon" => "weapon",
            "armor" => parts[1],
            "accessory" => parts[1],
            _ => parts[1],
        };
    }

    private static string KindOfSkill(string id) =>
        id.Contains("_buff", StringComparison.Ordinal) ? "buff"
        : id.Contains("_heal", StringComparison.Ordinal) ? "heal"
        : id.Contains("_debuff", StringComparison.Ordinal) ? "debuff"
        : id.Contains("_aoe", StringComparison.Ordinal) ? "aoe"
        : "attack";
}

/// <summary>경험치 곡선: seed/progression.json 의 curve 표를 그대로 쓴다.</summary>
public sealed class ExpCurve
{
    private readonly int[] _expToNext;
    private readonly int[] _cumulative;

    public ExpCurve(IReadOnlyList<SeedLevelRow> rows, int levelCap)
    {
        LevelCap = levelCap;
        _expToNext = new int[levelCap + 2];
        _cumulative = new int[levelCap + 2];
        foreach (var row in rows)
        {
            if (row.Level >= 1 && row.Level <= levelCap + 1)
            {
                _expToNext[row.Level] = row.ExpToNext;
                _cumulative[row.Level] = row.ExpCumulative;
            }
        }

        // 표가 일부만 있어도 동작하도록 마지막 값으로 채운다.
        for (var level = 1; level <= levelCap; level++)
        {
            if (_expToNext[level] == 0)
            {
                _expToNext[level] = _expToNext[level - 1] is > 0 ? _expToNext[level - 1] : 100;
            }
        }
    }

    public int LevelCap { get; }

    public int ExpToNext(int level) =>
        level >= 1 && level < _expToNext.Length ? _expToNext[level] : 0;

    public int Cumulative(int level) =>
        level >= 1 && level < _cumulative.Length ? _cumulative[level] : 0;

    /// <summary>곡선이 없을 때(테스트/폴백) 쓰는 값. seed 값이 있으면 항상 seed 가 이긴다.</summary>
    public static ExpCurve Fallback { get; } = new(
        Enumerable.Range(1, 60).Select(l => new SeedLevelRow(l, 50 + (l - 1) * 40, 0, 3)).ToList(), 60);
}

/// <summary>경제 규칙: 상점가·물약 배수, 50레벨 이상 지역의 화폐(tau).</summary>
public sealed class EconomyRules
{
    private readonly Dictionary<string, string> _currencyByMapKey;

    public EconomyRules(SeedEconomy design, IReadOnlyList<SeedMap> maps)
    {
        ShopPriceMultiplier = design.ShopPriceMultiplier;
        PotionPriceMultiplier = design.PotionPriceMultiplier;
        TauFromLevel = design.TauFromLevel;
        GoldCurrency = design.GoldCurrency;
        HighCurrency = design.HighCurrency;
        _currencyByMapKey = maps.ToDictionary(m => m.Key, m => m.Currency, StringComparer.OrdinalIgnoreCase);
    }

    public int ShopPriceMultiplier { get; }

    public int PotionPriceMultiplier { get; }

    public int TauFromLevel { get; }

    public string GoldCurrency { get; }

    public string HighCurrency { get; }

    public static EconomyRules Default { get; } = new(
        new SeedEconomy(12, 3, 50, "gold", "tau"),
        new List<SeedMap>());

    public string CurrencyForMap(string mapKey) =>
        _currencyByMapKey.TryGetValue(mapKey, out var currency) ? currency : GoldCurrency;

    public bool UsesHighCurrency(string mapKey) =>
        string.Equals(CurrencyForMap(mapKey), HighCurrency, StringComparison.OrdinalIgnoreCase);

    /// <summary>장비는 상점가 ×12, 소모품(물약)은 ×3 (seed 설계).</summary>
    public long BuyPrice(ItemDefinition item) => item.Price <= 0
        ? 0
        : item.Kind == ItemKinds.Consume
            ? item.Price * PotionPriceMultiplier
            : item.Price * ShopPriceMultiplier;
}

/// <summary>현재 프로세스가 사용하는 시드 런타임. 시드가 없으면 코드 기본값으로 폴백한다.</summary>
public static class SeedWorld
{
    private static SeedRuntime? _current;

    public static SeedRuntime? Current => _current;

    public static IReadOnlyList<MonsterTemplate> Templates => _current?.MonsterTemplates ?? MonsterTemplate.Default;

    public static IReadOnlyList<MapDefinition> Maps => _current?.Maps ?? new[] { MapDefinition.Default };

    public static ExpCurve Exp => _current?.ExpCurve ?? ExpCurve.Fallback;

    public static EconomyRules Economy => _current?.Economy ?? EconomyRules.Default;

    /// <summary>시드를 읽어 카탈로그(아이템·스킬·직업·강화·경험치·경제·몬스터·맵)를 교체한다.</summary>
    public static SeedRuntime Apply(SeedBundle bundle)
    {
        var runtime = new SeedRuntime(bundle);

        ItemCatalog.Replace(runtime.Items);
        SkillCatalog.Replace(runtime.Skills);
        ClassCatalog.Replace(runtime.Classes.Select(c => new ClassDefinition(
            c.Id, c.ClassId, c.Name, c.Role, c.ArmorType, c.RingSlots, c.Weapons,
            c.Unlock.IsExtension, c.Unlock.MinLevel, c.Unlock.RequiredQuestId,
            runtime.Bundle.Classes[c.Id].StartingWeapons.ToArray())));
        EnhancementTable.Replace(runtime.Bundle.EnhanceTable.Select(r => new EnhanceStep(
            r.Level, r.SuccessRate, r.BreakRate, r.FailEffect)));

        _current = runtime;
        return runtime;
    }

    public static SeedRuntime? ApplyFromDirectory(string? directory = null)
    {
        var resolved = directory ?? SeedLoader.FindDirectory();
        return resolved is null ? null : Apply(SeedLoader.Load(resolved));
    }

    /// <summary>테스트가 시드 적용 상태를 되돌릴 때 쓴다.</summary>
    public static void Reset() => _current = null;
}
