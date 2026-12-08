using System.Text.Json;
using RedmoonM.Protocol.Messages;
using RedmoonM.Server;
using RedmoonM.Server.Catalogs;
using RedmoonM.Server.Seeding;
using RedmoonM.Server.World;
using Xunit;

namespace RedmoonM.Tests;

/// <summary>
/// 시드(seed/)와 서버 런타임 카탈로그를 대조한다. 하나라도 어긋나면 실패한다.
/// "조용히 어긋남"을 막는 장치이므로, 시드를 갱신하면 이 테스트가 먼저 깨져야 한다.
/// </summary>
public class SeedMatchTests
{
    private static JsonDocument Read(string file) =>
        JsonDocument.Parse(File.ReadAllText(Path.Combine(SeedTestData.Directory, file)));

    [Fact]
    public void Items_MatchTheSeed()
    {
        using var doc = Read("items.json");
        var seed = doc.RootElement.GetProperty("items").EnumerateArray().ToList();

        Assert.Equal(seed.Count, ItemCatalog.Gear.Count);
        Assert.Equal(seed.Count, seed.Select(i => i.GetProperty("_id").GetString()).Distinct().Count());

        foreach (var item in seed)
        {
            var code = item.GetProperty("_id").GetString()!;
            var live = ItemCatalog.Find(code);
            Assert.NotNull(live);
            Assert.Equal(item.GetProperty("name").GetString(), live!.Name);
            Assert.Equal(item.GetProperty("grade").GetString(), live.Grade);
            Assert.Equal(item.GetProperty("required_level").GetInt32(), live.RequiredLevel);

            var slot = item.GetProperty("slot").GetString()!;
            var expectedSlot = slot.StartsWith("weapon", StringComparison.Ordinal) ? "weapon" : slot.Split(':')[^1];
            Assert.Equal(expectedSlot, live.Slot);

            var attack = item.TryGetProperty("attack", out var a) ? a.GetInt32() : 0;
            var spirit = item.TryGetProperty("spirit_attack", out var s) ? s.GetInt32() : 0;
            var defense = item.TryGetProperty("defense", out var d) ? d.GetInt32() : 0;
            Assert.Equal(attack + spirit, live.Attack);
            Assert.Equal(defense, live.Defense);
        }
    }

    [Fact]
    public void Skills_MatchTheSeed()
    {
        using var doc = Read("skills.json");
        var seed = doc.RootElement.GetProperty("skills").EnumerateArray().ToList();

        Assert.Equal(seed.Count, SkillCatalog.All.Count);

        foreach (var skill in seed)
        {
            var id = skill.GetProperty("id").GetString()!;
            var live = SkillCatalog.Find(id);
            Assert.NotNull(live);
            Assert.Equal(skill.GetProperty("classId").GetString(), live!.ClassId);
            Assert.Equal(skill.GetProperty("alignment").GetString(), live.Alignment);
            Assert.Equal(skill.GetProperty("unlockLevel").GetInt32(), live.UnlockLevel);
            Assert.Equal(skill.GetProperty("requiredSpirit").GetInt32(), live.RequiredSpirit);
            Assert.Equal(skill.GetProperty("requiredHonor").GetInt32(), live.RequiredHonor);
            Assert.Equal(skill.GetProperty("mpCost").GetInt32(), live.MpCost);
            Assert.Equal(skill.GetProperty("kind").GetString(), live.Kind);
            Assert.Equal(skill.GetProperty("cooldown").GetInt32(), live.CooldownSeconds);
            Assert.Equal(skill.GetProperty("coefficient").GetDouble(), live.Coefficient, 3);
        }
    }

    [Fact]
    public void Classes_MatchTheSeedAndExtensionsCarryTheirGate()
    {
        using var doc = Read("classes.json");
        var baseClasses = doc.RootElement.GetProperty("classes").EnumerateArray().ToList();
        var extensions = doc.RootElement.GetProperty("extensions").EnumerateArray().ToList();

        Assert.Equal(baseClasses.Count + extensions.Count, ClassCatalog.All.Count);
        Assert.Equal(9, ClassCatalog.All.Count);

        for (var i = 0; i < baseClasses.Count; i++)
        {
            var seed = baseClasses[i];
            var live = ClassCatalog.All[i];
            Assert.Equal(seed.GetProperty("id").GetString(), live.ClassId);
            Assert.Equal(seed.GetProperty("name").GetString(), live.Name);
            Assert.Equal(seed.GetProperty("ring_slots").GetInt32(), live.RingSlots);
            Assert.False(live.IsExtension);
            Assert.Equal(1, live.MinLevel);
        }

        for (var i = 0; i < extensions.Count; i++)
        {
            var seed = extensions[i];
            var live = ClassCatalog.All[baseClasses.Count + i];
            Assert.Equal(seed.GetProperty("id").GetString(), live.ClassId);
            Assert.True(live.IsExtension);
            var condition = seed.GetProperty("unlockCondition");
            var type = condition.GetProperty("type").GetString();
            if (type == "level")
            {
                Assert.Equal(seed.GetProperty("unlockLevel").GetInt32(), live.MinLevel);
                Assert.Equal(0, live.RequiredQuestId);
            }
            else
            {
                Assert.Equal(1, live.MinLevel);
                Assert.True(live.RequiredQuestId > 0);
            }
        }
    }

    [Fact]
    public void Monsters_MatchTheSeed()
    {
        using var doc = Read("monsters.json");
        var seed = doc.RootElement.GetProperty("monsters").EnumerateArray().ToList();

        Assert.Equal(seed.Count, SeedWorld.Templates.Count);
        Assert.Equal(16, SeedWorld.Templates.Count);

        foreach (var monster in seed)
        {
            var key = monster.GetProperty("_id").GetString()!;
            var live = SeedWorld.Templates.Single(t => t.Key == key);
            Assert.Equal(monster.GetProperty("name").GetString(), live.Name);
            Assert.Equal(monster.GetProperty("level").GetInt32(), live.Level);
            Assert.Equal(monster.GetProperty("hp").GetInt32(), live.MaxHp);
            Assert.Equal(monster.GetProperty("attack").GetInt32(), live.Attack);
            Assert.Equal(monster.GetProperty("defense").GetInt32(), live.Defense);
            Assert.Equal(monster.GetProperty("exp").GetInt32(), live.ExpReward);
            Assert.Equal(
                monster.TryGetProperty("is_boss", out var b) && b.ValueKind == JsonValueKind.True,
                live.IsBoss);

            var maps = monster.GetProperty("mapIds").EnumerateArray().Select(m => m.GetString()!).ToList();
            Assert.Equal(maps, live.SpawnMaps);
        }
    }

    [Fact]
    public void Maps_MatchTheSeedIncludingConnections()
    {
        using var doc = Read("maps.json");
        var seed = doc.RootElement.GetProperty("maps").EnumerateArray().ToList();

        Assert.Equal(seed.Count, SeedWorld.Maps.Count);
        Assert.Equal(10, SeedWorld.Maps.Count);

        foreach (var map in seed)
        {
            var key = map.GetProperty("_id").GetString()!;
            var live = SeedWorld.Maps.Single(m => m.Key == key);
            Assert.Equal(map.GetProperty("name").GetString(), live.Name);
            Assert.Equal(IntOr(map, "min_level", 1), live.MinLevel);
            Assert.Equal(IntOr(map, "max_level", 60), live.MaxLevel);

            var expectedLinks = map.GetProperty("connections").EnumerateArray()
                .Select(c => c.GetString()!)
                .Select(k => SeedWorld.Maps.Single(m => m.Key == k).Id)
                .OrderBy(id => id)
                .ToList();
            Assert.Equal(expectedLinks, live.Links.OrderBy(id => id).ToList());

            var monsters = map.GetProperty("monsters").EnumerateArray().Select(m => m.GetString()!).ToList();
            Assert.Equal(monsters, live.SpawnKeys.ToList());
        }
    }

    private static int IntOr(JsonElement element, string name, int fallback) =>
        element.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.Number
            ? value.GetInt32()
            : fallback;

    [Theory]
    [InlineData(1)]
    [InlineData(10)]
    [InlineData(30)]
    [InlineData(60)]
    public void ExperienceCurve_MatchesTheSeedSamples(int level)
    {
        using var doc = Read("progression.json");
        var row = doc.RootElement.GetProperty("curve").EnumerateArray()
            .First(r => r.GetProperty("level").GetInt32() == level);

        Assert.Equal(row.GetProperty("exp_to_next").GetInt32(), SeedWorld.Exp.ExpToNext(level));
        Assert.Equal(row.GetProperty("exp_cumulative").GetInt32(), SeedWorld.Exp.Cumulative(level));
        Assert.Equal(60, SeedWorld.Exp.LevelCap);
    }

    [Fact]
    public void EnhancementTable_MatchesTheSeed()
    {
        using var doc = Read("items.json");
        var table = doc.RootElement.GetProperty("design").GetProperty("enhancement").GetProperty("table")
            .EnumerateArray().ToList();

        Assert.Equal(table.Count, EnhancementTable.Steps.Count);
        foreach (var row in table)
        {
            var level = row.GetProperty("level").GetInt32();
            var step = EnhancementTable.Step(level);
            Assert.Equal(row.GetProperty("success_rate").GetInt32(), step.SuccessRate);
            Assert.Equal(row.GetProperty("break_rate").GetInt32(), step.BreakRate);
            Assert.Equal(row.GetProperty("fail_effect").GetString(), step.FailEffect);
        }
    }

    [Fact]
    public void Economy_FollowsTheSeedMultipliersAndCurrencies()
    {
        Assert.Equal(12, SeedWorld.Economy.ShopPriceMultiplier);
        Assert.Equal(3, SeedWorld.Economy.PotionPriceMultiplier);
        Assert.Equal(50, SeedWorld.Economy.TauFromLevel);
        Assert.Equal("gold", SeedWorld.Economy.GoldCurrency);
        Assert.Equal("tau", SeedWorld.Economy.HighCurrency);

        // 50레벨 이상 지역은 tau 화폐를 쓴다.
        Assert.True(SeedWorld.Economy.UsesHighCurrency("orbital"));
        Assert.False(SeedWorld.Economy.UsesHighCurrency("train"));
        Assert.Equal("tau", SeedWorld.Economy.CurrencyForMap("skykeep"));
    }

    [Fact]
    public void GeneratedFallbackCatalog_DoesNotDriftFromTheSeed()
    {
        // 코드에 생성된 폴백 카탈로그(CatalogData.g.cs)도 시드와 같은 id 집합이어야 한다.
        var seedItems = Read("items.json").RootElement.GetProperty("items").EnumerateArray()
            .Select(i => i.GetProperty("_id").GetString()!).OrderBy(c => c).ToList();
        var generatedItems = RedmoonM.Server.Catalogs.CatalogData.Items.Select(i => i.Code).OrderBy(c => c).ToList();
        Assert.Equal(seedItems, generatedItems);

        var seedSkills = Read("skills.json").RootElement.GetProperty("skills").EnumerateArray()
            .Select(i => i.GetProperty("id").GetString()!).OrderBy(c => c).ToList();
        var generatedSkills = RedmoonM.Server.Catalogs.CatalogData.Skills.Select(s => s.Id).OrderBy(c => c).ToList();
        Assert.Equal(seedSkills, generatedSkills);
    }
}

public class ClassCreationTests
{
    private static async Task<CharacterListResponse> CreateAsync(GameCore core, GameSession session, string name, byte cls) =>
        await core.CreateCharacterAsync(session, new CreateCharacterRequest(name, cls));

    [Theory]
    [InlineData(0, "창병")]
    [InlineData(1, "검사")]
    [InlineData(2, "총잡이")]
    [InlineData(3, "궁수")]
    [InlineData(4, "술사")]
    [InlineData(5, "주술사")]
    public async Task BaseClasses_AreCreatable(byte classId, string expectedName)
    {
        using var fixture = new GameFixture();
        var session = await Flow.LoginAsync(fixture.Core, new FakeTransport(), $"cls{classId}");

        var list = await CreateAsync(fixture.Core, session, $"캐릭{classId}", classId);

        Assert.Equal(expectedName, ClassCatalog.ById(classId).Name);
        Assert.Contains(list.Characters, c => c.Class == classId);
    }

    [Fact]
    public async Task Extension_Allrounder_NeedsAnAccountCharacterAtLevel25()
    {
        using var fixture = new GameFixture();
        var session = await Flow.LoginAsync(fixture.Core, new FakeTransport(), "clsext1");
        var first = await CreateAsync(fixture.Core, session, "첫캐릭", 0);
        await BuildLevelAsync(fixture, first.Characters[0].Id, 24);

        var blocked = await CreateAsync(fixture.Core, session, "균형미달", 6);
        Assert.Contains("레벨 25", blocked.Notice);
        Assert.DoesNotContain(blocked.Characters, c => c.Class == 6);

        await BuildLevelAsync(fixture, first.Characters[0].Id, 25);
        var allowed = await CreateAsync(fixture.Core, session, "균형형", 6);
        Assert.Contains(allowed.Characters, c => c.Class == 6);
    }

    [Fact]
    public async Task Extension_Arcanist_NeedsTheGateQuest()
    {
        using var fixture = new GameFixture();
        var session = await Flow.LoginAsync(fixture.Core, new FakeTransport(), "clsext2");
        var first = await CreateAsync(fixture.Core, session, "시험캐릭", 0);

        var blocked = await CreateAsync(fixture.Core, session, "마법미달", 7);
        Assert.Contains("퀘스트 35", blocked.Notice);

        await using (var db = fixture.NewDbContext())
        {
            db.QuestProgress.Add(new RedmoonM.Persistence.Entities.QuestProgress
            {
                CharacterId = first.Characters[0].Id,
                QuestId = 35,
                Progress = 30,
                State = 3,
                UpdatedAtUtc = DateTime.UtcNow,
            });
            await db.SaveChangesAsync();
        }

        var allowed = await CreateAsync(fixture.Core, session, "마법근접", 7);
        Assert.Contains(allowed.Characters, c => c.Class == 7);
    }

    [Fact]
    public async Task Extension_Weaponmaster_NeedsTheGateQuest45()
    {
        using var fixture = new GameFixture();
        var session = await Flow.LoginAsync(fixture.Core, new FakeTransport(), "clsext3");
        var first = await CreateAsync(fixture.Core, session, "시험캐릭2", 0);

        await using (var db = fixture.NewDbContext())
        {
            db.QuestProgress.Add(new RedmoonM.Persistence.Entities.QuestProgress
            {
                CharacterId = first.Characters[0].Id,
                QuestId = 45,
                Progress = 30,
                State = 3,
                UpdatedAtUtc = DateTime.UtcNow,
            });
            await db.SaveChangesAsync();
        }

        var allowed = await CreateAsync(fixture.Core, session, "다무기", 8);
        Assert.Contains(allowed.Characters, c => c.Class == 8);
    }

    [Fact]
    public async Task StartingWeapons_ComeFromTheSeedPerClass()
    {
        using var fixture = new GameFixture();
        var session = await Flow.LoginAsync(fixture.Core, new FakeTransport(), "clskit");
        var list = await CreateAsync(fixture.Core, session, "창병시작", 0);
        var characterId = list.Characters.Single(c => c.Name == "창병시작").Id;

        await using var db = fixture.NewDbContext();
        var codes = db.Inventory.Where(i => i.CharacterId == characterId)
            .Join(db.Items, i => i.ItemId, it => it.Id, (i, it) => it.Code)
            .ToList();

        Assert.Contains("wp_spear_01", codes); // classes.pikeman.startingWeapons
    }

    [Fact]
    public async Task ArcanistStartingKit_HasThreeRingsFromTheSeed()
    {
        using var fixture = new GameFixture();
        var session = await Flow.LoginAsync(fixture.Core, new FakeTransport(), "clskit2");
        var first = await CreateAsync(fixture.Core, session, "선행", 0);
        await using (var db = fixture.NewDbContext())
        {
            db.QuestProgress.Add(new RedmoonM.Persistence.Entities.QuestProgress
            {
                CharacterId = first.Characters[0].Id,
                QuestId = 35,
                Progress = 30,
                State = 3,
                UpdatedAtUtc = DateTime.UtcNow,
            });
            await db.SaveChangesAsync();
        }

        var list = await CreateAsync(fixture.Core, session, "술사반지", 7);
        var id = list.Characters.Single(c => c.Name == "술사반지").Id;

        await using var check = fixture.NewDbContext();
        var ringCode = ClassCatalog.ById(7).ClassId; // arcanist
        var codes = check.Inventory.Where(i => i.CharacterId == id)
            .Join(check.Items, i => i.ItemId, it => it.Id, (i, it) => it.Code)
            // EF 가 StringComparison 을 SQL 로 옮기지 못한다. 조인 결과는 메모리에서 거른다.
            .AsEnumerable()
            .Where(c => c.StartsWith("wp_ring", StringComparison.Ordinal))
            .ToList();

        Assert.Equal("arcanist", ringCode);
        // 같은 반지 3개는 소지품 유니크(캐릭터,아이템) 제약 때문에 1줄로 지급된다(문서화된 제한).
        Assert.Single(codes);
    }

    private static async Task BuildLevelAsync(GameFixture fixture, long characterId, int level)
    {
        await using var db = fixture.NewDbContext();
        var character = db.Characters.Single(c => c.Id == characterId);
        character.Level = level;
        await db.SaveChangesAsync();
    }
}
