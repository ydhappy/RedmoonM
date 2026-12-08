using System.Text.Json;
using RedmoonM.Server.Catalogs;
using RedmoonM.Server.Mvp;

namespace RedmoonM.Server.Gm;

/// <summary>
/// //reload reads the seed files again and swaps the in-memory catalogs. The seed directory is
/// configuration (Game:SeedDirectory); when it is missing the command reports exactly that instead
/// of pretending the reload worked. Drop tables live inside the monster templates, which are read
/// at boot, so //reload drops only re-validates the codes and says a restart is needed for rates.
/// </summary>
public sealed class CatalogReloader
{
    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        PropertyNameCaseInsensitive = true,
    };

    private readonly string _seedDirectory;

    public CatalogReloader(string seedDirectory) => _seedDirectory = seedDirectory;

    public string SeedDirectory => _seedDirectory;

    /// <summary>
    /// MVP 프로필이면 //reload 를 막는다. seed/mvp 는 기존 items.json 스키마(_id 문자열)가 아니라
    /// 숫자 id 스키마라, 다시 읽으면 카탈로그가 반토로 깨진다. 데이터 갱신은 재기동으로 한다.
    /// </summary>
    private static ReloadResult? MvpRefusal() =>
        MvpProfile.Active
            ? ReloadResult.Fail("MVP 프로필(seed/mvp)에서는 //reload 대신 서버를 재기동하세요")
            : null;

    public ReloadResult ReloadItems()
    {
        if (MvpRefusal() is { } refused)
        {
            return refused;
        }

        var path = Path.Combine(_seedDirectory, "items.json");
        if (!File.Exists(path))
        {
            return ReloadResult.Fail($"시드 파일이 없습니다: {path}");
        }

        var document = JsonDocument.Parse(File.ReadAllText(path));
        if (!document.RootElement.TryGetProperty("items", out var items))
        {
            return ReloadResult.Fail("items.json 에 items 배열이 없습니다");
        }

        var definitions = new List<ItemDefinition>();
        foreach (var row in items.EnumerateArray())
        {
            var slot = row.TryGetProperty("slot", out var slotElement) ? slotElement.GetString() ?? "weapon" : "weapon";
            var category = slot.StartsWith("armor", StringComparison.Ordinal) ? "armor"
                : slot.StartsWith("accessory", StringComparison.Ordinal) ? "accessory" : "weapon";
            var mappedSlot = slot.Contains(':') ? slot.Split(':', 2)[1] : slot;
            mappedSlot = mappedSlot switch
            {
                "heavy_gun" or "gun" or "bow" or "wand" or "sword" or "spear" => "weapon",
                _ => mappedSlot,
            };

            // 기동 시 SeedRuntime.SlotOf 와 같은 규칙: "weapon:*" 는 종류와 무관하게 무기 칸이다
            // (반지형 무기 weapon:ring 포함). 예전에는 반지가 ring 칸으로 가 시드 대조가 어ッت다.
            if (slot.StartsWith("weapon", StringComparison.Ordinal))
            {
                mappedSlot = "weapon";
            }

            var classes = row.TryGetProperty("classes", out var classElement)
                ? classElement.EnumerateArray().Select(c => c.GetString() ?? "all").ToArray()
                : new[] { "all" };

            definitions.Add(new ItemDefinition(
                row.GetProperty("_id").GetString() ?? string.Empty,
                row.GetProperty("name").GetString() ?? string.Empty,
                category == "weapon" ? Protocol.Messages.ItemKinds.Weapon : Protocol.Messages.ItemKinds.Armor,
                mappedSlot,
                category,
                row.TryGetProperty("required_level", out var level) ? level.GetInt32() : 1,
                (row.TryGetProperty("attack", out var attack) && attack.ValueKind == JsonValueKind.Number ? attack.GetInt32() : 0)
                    + (row.TryGetProperty("spirit_attack", out var spiritAttack) && spiritAttack.ValueKind == JsonValueKind.Number ? spiritAttack.GetInt32() : 0),
                row.TryGetProperty("defense", out var defense) && defense.ValueKind == JsonValueKind.Number ? defense.GetInt32() : 0,
                row.TryGetProperty("price", out var price) && price.ValueKind == JsonValueKind.Number ? price.GetInt32() : 0,
                row.TryGetProperty("grade", out var grade) ? grade.GetString() ?? "일반" : "일반",
                1,
                classes));
        }

        if (definitions.Count == 0)
        {
            return ReloadResult.Fail("items.json 에 유효한 아이템이 없습니다");
        }

        ItemCatalog.Replace(definitions);
        return ReloadResult.Ok($"{definitions.Count}개 아이템 재적재", definitions.Count);
    }

    public ReloadResult ReloadSkills()
    {
        if (MvpRefusal() is { } refused)
        {
            return refused;
        }
        var path = Path.Combine(_seedDirectory, "skills.json");
        if (!File.Exists(path))
        {
            return ReloadResult.Fail($"시드 파일이 없습니다: {path}");
        }

        var document = JsonDocument.Parse(File.ReadAllText(path));
        if (!document.RootElement.TryGetProperty("skills", out var skills))
        {
            return ReloadResult.Fail("skills.json 에 skills 배열이 없습니다");
        }

        var definitions = new List<SkillDefinition>();
        foreach (var row in skills.EnumerateArray())
        {
            definitions.Add(new SkillDefinition(
                row.GetProperty("id").GetString() ?? string.Empty,
                row.GetProperty("classId").GetString() ?? string.Empty,
                row.GetProperty("name").GetString() ?? string.Empty,
                row.GetProperty("kind").GetString() ?? "attack",
                row.GetProperty("alignment").GetString() ?? "good",
                row.TryGetProperty("unlockLevel", out var unlock) ? unlock.GetInt32() : 1,
                row.TryGetProperty("mpCost", out var mp) ? mp.GetInt32() : 0,
                row.TryGetProperty("cooldown", out var cooldown) ? cooldown.GetInt32() : 1,
                row.TryGetProperty("coefficient", out var coefficient) ? coefficient.GetDouble() : 1.0,
                row.TryGetProperty("requiredSpirit", out var spirit) ? spirit.GetInt32() : 0,
                row.TryGetProperty("requiredHonor", out var honor) ? honor.GetInt32() : 0));
        }

        if (definitions.Count == 0)
        {
            return ReloadResult.Fail("skills.json 에 유효한 스킬이 없습니다");
        }

        SkillCatalog.Replace(definitions);
        return ReloadResult.Ok($"{definitions.Count}개 스킬 재적재", definitions.Count);
    }

    /// <summary>Both catalogs; item rows in the database are re-seeded from the new list by the caller.</summary>
    public ReloadResult ReloadAll()
    {
        var items = ReloadItems();
        if (!items.Success)
        {
            return items;
        }

        var skills = ReloadSkills();
        return skills.Success
            ? ReloadResult.Ok($"아이템 {items.Count}개 · 스킬 {skills.Count}개 재적재", items.Count + skills.Count)
            : skills;
    }

    /// <summary>Re-checks that every monster drop code exists in the current item catalog.</summary>
    public ReloadResult ValidateDrops(IEnumerable<World.MonsterTemplate> templates)
    {
        var missing = new List<string>();
        foreach (var template in templates.Where(t => !string.IsNullOrEmpty(t.DropItemCode)))
        {
            if (ItemCatalog.Find(template.DropItemCode) is null)
            {
                missing.Add($"{template.Name}:{template.DropItemCode}");
            }
        }

        return missing.Count == 0
            ? ReloadResult.Ok("드랍 코드 검증 통과 · 확률/수량 변경은 재시작 필요", 0)
            : ReloadResult.Fail($"드랍 코드 누락: {string.Join(", ", missing)}");
    }
}

/// <summary>Outcome of a catalog reload.</summary>
public sealed record ReloadResult(bool Success, string Message, int Count)
{
    public static ReloadResult Ok(string message, int count) => new(true, message, count);

    public static ReloadResult Fail(string message) => new(false, message, 0);
}
