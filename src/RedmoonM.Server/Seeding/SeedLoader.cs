using System.Text.Json;

namespace RedmoonM.Server.Seeding;

/// <summary>
/// 읽기 전용 seed/ 데이터를 서버 런타임 모델로 옮긴다. 모든 게임 콘텐츠(직업·아이템·스킬·몬스터·맵·
/// 경험치·경제)는 이 로더를 통해서만 들어오고, 로더가 없을 때만 코드 기본값으로 폴백한다.
/// </summary>
public sealed class SeedBundle
{
    public required string Directory { get; init; }
    public required IReadOnlyList<SeedClass> Classes { get; init; }
    public required IReadOnlyList<SeedItem> Items { get; init; }
    public required IReadOnlyList<SeedSkill> Skills { get; init; }
    public required IReadOnlyList<SeedMonster> Monsters { get; init; }
    public required IReadOnlyList<SeedMap> Maps { get; init; }
    public required IReadOnlyList<SeedLevelRow> Curve { get; init; }
    public required SeedEconomy Economy { get; init; }
    public required IReadOnlyList<SeedEnhanceRow> EnhanceTable { get; init; }
    public required int LevelCap { get; init; }
    public required int BonusPointsPerLevel { get; init; }
    public required int MaxEnhanceLevel { get; init; }
    public required int SafeEnhanceUntil { get; init; }
    public required int BreakEnhanceFrom { get; init; }
}

public sealed record SeedClass(
    string Id,
    string Name,
    string Role,
    int Str,
    int Spr,
    int Dex,
    int Pow,
    IReadOnlyList<string> Weapons,
    IReadOnlyList<string> StartingWeapons,
    int RingSlots,
    string ArmorType,
    bool IsExtension,
    int MinLevel,
    int RequiredQuestId);

public sealed record SeedItem(
    string Code,
    string Name,
    string Grade,
    string Slot,
    int RequiredLevel,
    int Attack,
    int SpiritAttack,
    int Defense,
    int Price,
    int SellPrice,
    int MaxStack,
    IReadOnlyList<string> Classes,
    IReadOnlyList<string> DropFrom,
    string RefineCode,
    int RefineQuantity,
    int EnhanceBaseValue = 0,
    int MaxEnhance = 0,
    int PriceV2 = 0);

public sealed record SeedSkill(
    string Id,
    string ClassId,
    string Alignment,
    int UnlockLevel,
    int Spirit,
    int Honor,
    int MpCost,
    double CooldownSeconds,
    string Kind = "",
    double Coefficient = 1,
    int PointCost = 0,
    string PrerequisiteSkillId = "",
    int MaxRank = 1,
    string RequiredWeaponType = "");

public sealed record SeedMonster(
    int TemplateId,
    string Key,
    string Name,
    int Level,
    bool IsBoss,
    string AttackType,
    int Hp,
    int Attack,
    int Defense,
    int Exp,
    IReadOnlyList<string> MapKeys,
    string DropItemCode,
    double DropChance,
    int SpawnCount,
    double RespawnSeconds);

public sealed record SeedMap(
    int Id,
    string Key,
    string Name,
    int MinLevel,
    int MaxLevel,
    IReadOnlyList<string> Connections,
    bool SafeZone,
    string Currency,
    int Width,
    int Height,
    IReadOnlyList<string> MonsterKeys);

public sealed record SeedLevelRow(int Level, int ExpToNext, int ExpCumulative, int BonusPoints);

public sealed record SeedEnhanceRow(int Level, int SuccessRate, int BreakRate, string FailEffect, int Cost);

public sealed record SeedEconomy(int ShopPriceMultiplier, int PotionPriceMultiplier, int TauFromLevel, string GoldCurrency, string HighCurrency);

public static class SeedLoader
{
    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        PropertyNameCaseInsensitive = true,
        ReadCommentHandling = JsonCommentHandling.Skip,
        AllowTrailingCommas = true,
    };

    /// <summary>seed/items.json 이 있는 폴더를 찾는다(저장소 루트·src 하위·출력 폴더 순).</summary>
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
                var candidate = Path.Combine(dir.FullName, "seed");
                if (File.Exists(Path.Combine(candidate, "items.json")))
                {
                    return candidate;
                }

                dir = dir.Parent;
            }
        }

        return null;
    }

    public static SeedBundle Load(string directory)
    {
        var itemsDoc = Read(directory, "items.json");
        var skillsDoc = Read(directory, "skills.json");
        var classesDoc = Read(directory, "classes.json");
        var monstersDoc = Read(directory, "monsters.json");
        var mapsDoc = Read(directory, "maps.json");
        var progressionDoc = Read(directory, "progression.json");
        var currencyPath = Path.Combine(directory, "currency.json");
        var currencyDoc = File.Exists(currencyPath) ? JsonDocument.Parse(File.ReadAllText(currencyPath)) : null;

        var classes = new List<SeedClass>();
        foreach (var element in classesDoc.RootElement.GetProperty("classes").EnumerateArray())
        {
            classes.Add(ReadClass(element, isExtension: false));
        }

        if (classesDoc.RootElement.TryGetProperty("extensions", out var extensions))
        {
            foreach (var element in extensions.EnumerateArray())
            {
                classes.Add(ReadClass(element, isExtension: true));
            }
        }

        var items = new List<SeedItem>();
        foreach (var element in itemsDoc.RootElement.GetProperty("items").EnumerateArray())
        {
            var slot = Str(element, "slot");
            var price = Int(element, "price");
            var grade = Str(element, "grade");
            var (refineCode, refineQty) = RefineOf(grade);
            items.Add(new SeedItem(
                Code: FirstStr(element, "id", "_id"),
                Name: Str(element, "name"),
                Grade: grade,
                Slot: slot,
                RequiredLevel: FirstInt(element, 1, "required_level", "requiredLevel"),
                Attack: FirstInt(element, 0, "attack", "base_attack", "baseAttack"),
                SpiritAttack: FirstInt(element, 0, "spirit_attack", "spiritAttack"),
                Defense: FirstInt(element, 0, "defense", "base_defense", "baseDefense"),
                Price: price,
                SellPrice: Math.Max(1, price / 3),
                MaxStack: slot.Length == 0 || slot == "consumable" ? 99 : 1,
                Classes: StrListAny(element, "classes"),
                DropFrom: StrListAny(element, "dropSources", "drop_from"),
                RefineCode: refineCode,
                RefineQuantity: refineQty,
                EnhanceBaseValue: FirstInt(element, 0, "enhanceBaseValue"),
                MaxEnhance: FirstInt(element, 0, "maxEnhance"),
                PriceV2: FirstInt(element, 0, "priceV2")));
        }

        var skills = new List<SeedSkill>();
        foreach (var element in skillsDoc.RootElement.GetProperty("skills").EnumerateArray())
        {
            skills.Add(new SeedSkill(
                Id: FirstStr(element, "id", "_id"),
                ClassId: FirstStr(element, "classId", "class"),
                Alignment: Str(element, "alignment"),
                UnlockLevel: FirstInt(element, 1, "unlockLevel", "unlock_level"),
                Spirit: FirstInt(element, 0, "requiredSpirit", "required_spirit", "spirit"),
                Honor: FirstInt(element, 0, "requiredHonor", "required_honor"),
                MpCost: FirstInt(element, 0, "mpCost", "mp_cost"),
                CooldownSeconds: Dbl(element, "cooldown", Dbl(element, "cooldown_seconds", 1)),
                Kind: Str(element, "kind"),
                Coefficient: Dbl(element, "coefficient", 1),
                PointCost: FirstInt(element, 0, "pointCost"),
                PrerequisiteSkillId: FirstStr(element, "prerequisiteSkillId"),
                MaxRank: FirstInt(element, 1, "maxRank"),
                RequiredWeaponType: FirstStr(element, "requiredWeaponType")));
        }

        var monsters = new List<SeedMonster>();
        var index = 0;
        foreach (var element in monstersDoc.RootElement.GetProperty("monsters").EnumerateArray())
        {
            index++;
            monsters.Add(new SeedMonster(
                TemplateId: index,
                Key: FirstStr(element, "id", "_id"),
                Name: Str(element, "name"),
                Level: Int(element, "level", 1),
                IsBoss: element.TryGetProperty("is_boss", out var boss) && boss.ValueKind == JsonValueKind.True,
                AttackType: Str(element, "attackType"),
                Hp: Int(element, "hp", 40),
                Attack: Int(element, "attack", 6),
                Defense: Int(element, "defense", 1),
                Exp: Int(element, "exp", 10),
                MapKeys: StrList(element, "mapIds"),
                DropItemCode: string.Empty,
                DropChance: 0,
                SpawnCount: 6,
                RespawnSeconds: 12));
        }

        var maps = new List<SeedMap>();
        var mapIndex = 0;
        foreach (var element in mapsDoc.RootElement.GetProperty("maps").EnumerateArray())
        {
            mapIndex++;
            var monet = Str(element, "currency");
            maps.Add(new SeedMap(
                Id: mapIndex,
                Key: FirstStr(element, "id", "_id"),
                Name: Str(element, "name"),
                MinLevel: FirstInt(element, 1, "min_level", "minLevel"),
                MaxLevel: FirstInt(element, 60, "max_level", "maxLevel"),
                Connections: StrList(element, "connections"),
                SafeZone: element.TryGetProperty("safeZone", out var safe) && safe.ValueKind == JsonValueKind.True,
                Currency: monet.Length == 0 ? "gold" : monet,
                Width: 256,
                Height: 256,
                MonsterKeys: StrList(element, "monsters")));
        }

        var curve = new List<SeedLevelRow>();
        if (progressionDoc.RootElement.TryGetProperty("curve", out var curveElement))
        {
            foreach (var row in curveElement.EnumerateArray())
            {
                curve.Add(new SeedLevelRow(
                    Int(row, "level"),
                    Int(row, "exp_to_next"),
                    Int(row, "exp_cumulative"),
                    Int(row, "bonus_points", 3)));
            }
        }

        var design = progressionDoc.RootElement.GetProperty("design");
        var enhance = new List<SeedEnhanceRow>();
        var maxEnhance = 20;
        var safeUntil = 5;
        var breakFrom = 13;
        if (itemsDoc.RootElement.TryGetProperty("design", out var itemDesign)
            && itemDesign.TryGetProperty("enhancement", out var enhancement))
        {
            maxEnhance = Int(enhancement, "max_level", 20);
            safeUntil = Int(enhancement, "safe_until", 5);
            breakFrom = Int(enhancement, "break_from", 13);
            if (enhancement.TryGetProperty("table", out var table))
            {
                foreach (var row in table.EnumerateArray())
                {
                    enhance.Add(new SeedEnhanceRow(
                        Int(row, "level"),
                        Int(row, "success_rate", Int(row, "success")),
                        Int(row, "break_rate"),
                        Str(row, "fail_effect"),
                        Int(row, "cost")));
                }
            }
        }

        var economy = new SeedEconomy(
            ShopPriceMultiplier: 12,
            PotionPriceMultiplier: 3,
            TauFromLevel: 50,
            GoldCurrency: "gold",
            HighCurrency: "tau");

        if (currencyDoc is not null)
        {
            var currencies = currencyDoc.RootElement.GetProperty("currencies");
            var ids = currencies.EnumerateArray().Select(c => Str(c, "id")).Where(id => id.Length > 0).ToList();
            if (ids.Count >= 2)
            {
                economy = economy with { GoldCurrency = ids[0], HighCurrency = ids[1] };
            }
        }

        return new SeedBundle
        {
            Directory = directory,
            Classes = classes,
            Items = items,
            Skills = skills,
            Monsters = monsters,
            Maps = maps,
            Curve = curve,
            Economy = economy,
            EnhanceTable = enhance,
            LevelCap = Int(design, "level_cap", 60),
            BonusPointsPerLevel = Int(design, "bonus_points_per_level", 3),
            MaxEnhanceLevel = maxEnhance,
            SafeEnhanceUntil = safeUntil,
            BreakEnhanceFrom = breakFrom,
        };
    }

    private static (string Code, int Quantity) RefineOf(string grade) => grade switch
    {
        "고급" => ("ash_dust", 3),
        "희귀" => ("tide_shard", 2),
        "전설" => ("tide_shard", 3),
        _ => ("ash_dust", 1),
    };

    private static SeedClass ReadClass(JsonElement element, bool isExtension)
    {
        var growth = element.TryGetProperty("growth", out var g) ? g : default;
        var weapons = StrList(element, "weapons");
        if (weapons.Count == 0)
        {
            weapons = StrList(element, "startingWeapons");
        }

        // Seed gives unlockLevel + unlockCondition({type, level, questId}); quest ids are names,
        // so the numeric gate quest is resolved from the two "전직 시험" quests (35, 45).
        var unlockLevel = Int(element, "unlockLevel", 1);
        var gateQuest = 0;
        if (isExtension && element.TryGetProperty("unlockCondition", out var condition)
            && condition.ValueKind == JsonValueKind.Object)
        {
            var type = Str(condition, "type");
            if (string.Equals(type, "quest", StringComparison.OrdinalIgnoreCase))
            {
                gateQuest = unlockLevel >= 45 ? 45 : 35;
            }
        }

        var startingWeapons = new List<string>();
        if (element.TryGetProperty("startingWeapons", out var starting) && starting.ValueKind == JsonValueKind.Array)
        {
            foreach (var row in starting.EnumerateArray())
            {
                var itemId = Str(row, "itemId");
                if (itemId.Length > 0)
                {
                    startingWeapons.Add(itemId);
                }
            }
        }

        return new SeedClass(
            Id: Str(element, "id") is { Length: > 0 } id ? id : Str(element, "_id"),
            Name: Str(element, "name"),
            Role: Str(element, "role"),
            Str: growth.ValueKind == JsonValueKind.Object ? Int(growth, "str", 10) : 10,
            Spr: growth.ValueKind == JsonValueKind.Object ? Int(growth, "spr", 10) : 10,
            Dex: growth.ValueKind == JsonValueKind.Object ? Int(growth, "dex", 10) : 10,
            Pow: growth.ValueKind == JsonValueKind.Object ? Int(growth, "pow", 10) : 10,
            Weapons: weapons,
            StartingWeapons: startingWeapons,
            RingSlots: Int(element, "ring_slots"),
            ArmorType: Str(element, "armor_type"),
            IsExtension: isExtension,
            MinLevel: isExtension && gateQuest == 0 ? Math.Max(1, unlockLevel) : 1,
            RequiredQuestId: gateQuest);
    }

    private static JsonDocument Read(string directory, string file)
    {
        var path = Path.Combine(directory, file);
        if (!File.Exists(path))
        {
            throw new FileNotFoundException($"시드 파일이 없습니다: {path}", path);
        }

        return JsonDocument.Parse(File.ReadAllText(path));
    }

    private static string FirstStr(JsonElement element, params string[] names)
    {
        foreach (var name in names)
        {
            var value = Str(element, name);
            if (value.Length > 0)
            {
                return value;
            }
        }

        return string.Empty;
    }

    private static int FirstInt(JsonElement element, int fallback, params string[] names)
    {
        foreach (var name in names)
        {
            if (element.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.Number)
            {
                return value.GetInt32();
            }
        }

        return fallback;
    }

    private static string Str(JsonElement element, string name) =>
        element.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.String ? value.GetString() ?? string.Empty : string.Empty;

    private static int Int(JsonElement element, string name, int fallback = 0) =>
        element.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.Number ? value.GetInt32() : fallback;

    private static double Dbl(JsonElement element, string name, double fallback = 0) =>
        element.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.Number ? value.GetDouble() : fallback;

    private static IReadOnlyList<string> StrListAny(JsonElement element, params string[] names)
    {
        foreach (var name in names)
        {
            var list = StrList(element, name);
            if (list.Count > 0)
            {
                return list;
            }
        }

        return Array.Empty<string>();
    }

    private static IReadOnlyList<string> StrList(JsonElement element, string name)
    {
        if (!element.TryGetProperty(name, out var value) || value.ValueKind != JsonValueKind.Array)
        {
            return Array.Empty<string>();
        }

        return value.EnumerateArray()
            .Where(v => v.ValueKind == JsonValueKind.String)
            .Select(v => v.GetString() ?? string.Empty)
            .Where(v => v.Length > 0)
            .ToList();
    }
}
