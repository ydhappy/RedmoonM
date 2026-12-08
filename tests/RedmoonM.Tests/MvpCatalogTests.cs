using System.Text.Json;
using RedmoonM.Server.Mvp;
using RedmoonM.Server.Seeding;
using Xunit;

namespace RedmoonM.Tests;

/// <summary>
/// seed/mvp 로더·카탈로그 단위 테스트. 프로세스 전역 카탈로그를 건드리지 않고 번들만 읽는다
/// (전역 교체는 MvpServerTests 가 담당하고, 끝나면 레거시 시드로 되돌린다).
/// </summary>
public class MvpCatalogTests
{
    private static readonly Lazy<MvpSeedBundle> LazyBundle = new(() =>
    {
        var directory = MvpSeedLoader.FindDirectory();
        Assert.NotNull(directory);
        return MvpSeedLoader.Load(directory!);
    });

    private static MvpSeedBundle Bundle => LazyBundle.Value;

    private static MvpCatalog Catalog => new(Bundle);

    private static JsonDocument Seed(string file) =>
        JsonDocument.Parse(File.ReadAllText(Path.Combine(Bundle.Directory, file)));

    [Fact]
    public void Loader_ReadsAllSeedFiles()
    {
        Assert.Equal("mvp-1", Bundle.Version);
        Assert.Equal(4, Bundle.Classes.Count);
        Assert.Equal(10, Bundle.Items.Count);
        Assert.Equal(5, Bundle.Monsters.Count);
        Assert.Equal(3, Bundle.Npcs.Count);
        Assert.Equal(12, Bundle.Skills.Count);
        Assert.Equal(1, Bundle.Map.Id);
        Assert.NotNull(Bundle.World);            // world.json (256×192 대륙 격자)
    }

    [Fact]
    public void Loader_IdsMatchSeedFilesExactly()
    {
        var catalog = Catalog.Dump();

        using var classes = Seed("classes.json");
        using var items = Seed("items.json");
        using var monsters = Seed("monsters.json");
        using var npcs = Seed("npcs.json");
        using var skills = Seed("skills.json");
        using var map = Seed("map-plaza.json");

        Assert.Equal(classes.RootElement.GetProperty("classes").EnumerateArray().Select(c => c.GetProperty("id").GetInt32()).ToList(),
            catalog.Classes.Select(c => c.Id).ToList());
        Assert.Equal(items.RootElement.GetProperty("items").EnumerateArray().Select(i => i.GetProperty("id").GetInt32()).ToList(),
            catalog.Items.Select(i => i.Id).ToList());
        Assert.Equal(monsters.RootElement.GetProperty("monsters").EnumerateArray().Select(m => m.GetProperty("id").GetInt32()).ToList(),
            catalog.Monsters.Select(m => m.Id).ToList());
        Assert.Equal(npcs.RootElement.GetProperty("npcs").EnumerateArray().Select(n => n.GetProperty("id").GetInt32()).ToList(),
            catalog.Npcs.Select(n => n.Id).ToList());
        Assert.Equal(skills.RootElement.GetProperty("skills").EnumerateArray().Select(s => s.GetProperty("id").GetInt32()).ToList(),
            catalog.Skills.Select(s => s.Id).ToList());
        Assert.Equal(map.RootElement.GetProperty("map").GetProperty("id").GetInt32(), catalog.Maps.Single().Id);
    }

    [Fact]
    public void Classes_CarryTheirThreeSkillsAndBaseStats()
    {
        var catalog = Catalog;
        foreach (var cls in Bundle.Classes)
        {
            Assert.Equal(3, catalog.SkillsFor(cls.Id).Count);
            // classes.json 의 skills[] 역참조가 실제 스킬과 일치한다.
            Assert.Equal(cls.Skills.OrderBy(x => x), catalog.SkillsFor(cls.Id).Select(s => s.Id).OrderBy(x => x));
        }

        var knight = catalog.Class(0)!;
        Assert.Equal("knight", knight.Code);
        Assert.Equal("기사", knight.Name);
        Assert.Equal(16, knight.Str);
        Assert.Equal(10, knight.Agi);
        Assert.Equal(16, knight.Vit);
        Assert.Equal(180, knight.Hp);
        Assert.Equal(60, knight.Mp);
        Assert.Equal(1.0, knight.AtkSpeed, 3);

        Assert.Equal(new[] { "knight", "archer", "mage", "priest" }, Bundle.Classes.OrderBy(c => c.Id).Select(c => c.Code));
    }

    [Fact]
    public void Items_KeepClassRestrictions()
    {
        var catalog = Catalog;

        // 무쇠 장검(1001)은 기사 전용
        Assert.True(catalog.CanUseItem(1001, 0));
        Assert.False(catalog.CanUseItem(1001, 1));
        Assert.False(catalog.CanUseItem(1001, 2));
        Assert.False(catalog.CanUseItem(1001, 3));

        // 단궁(1004)은 궁수 전용, 지팡이(1005)는 마법사·사제
        Assert.False(catalog.CanUseItem(1004, 0));
        Assert.True(catalog.CanUseItem(1004, 1));
        Assert.False(catalog.CanUseItem(1005, 1));
        Assert.True(catalog.CanUseItem(1005, 2));
        Assert.True(catalog.CanUseItem(1005, 3));

        // 가죽 상의(1003)는 4직업 공용
        foreach (var classId in new[] { 0, 1, 2, 3 })
        {
            Assert.True(catalog.CanUseItem(1003, classId));
        }

        // 소모품·재료는 classes 배열이 없어 모두 사용 가능
        Assert.True(catalog.CanUseItem(2001, 3));
    }

    [Fact]
    public void Items_CarryStatsEffectsAndStackLimit()
    {
        var catalog = Catalog;

        var sword = catalog.Item(1001)!;
        Assert.Equal(14, sword.Attack);
        Assert.Equal("weapon", sword.EquipSlot);
        Assert.Equal(1200, sword.Price);

        var staff = catalog.Item(1005)!;
        Assert.Equal(15, staff.MagicAttack);
        Assert.Equal(0, staff.Attack);

        var potion = catalog.Item(2001)!;
        Assert.Equal("consume", potion.Kind);
        Assert.Equal(120, potion.Effect["hp"]);
        Assert.Equal(50, potion.Stack);
        Assert.Equal(10, potion.Price);

        var mana = catalog.Item(2002)!;
        Assert.Equal(90, mana.Effect["mp"]);
        Assert.Equal(12, mana.Price);

        var chest = catalog.Item(3003)!;
        Assert.Equal(1, chest.Stack);
        Assert.False(chest.Equippable);
    }

    [Fact]
    public void Skills_AreOwnedByExactlyOneClass()
    {
        var catalog = Catalog;

        Assert.True(catalog.CanUseSkill(10001, 0));   // 강타 · 기사
        Assert.False(catalog.CanUseSkill(10001, 2));
        Assert.True(catalog.CanUseSkill(10021, 2));   // 화염구 · 마법사
        Assert.False(catalog.CanUseSkill(10021, 0));
        Assert.True(catalog.CanUseSkill(10031, 3));   // 치유 · 사제

        foreach (var skill in Bundle.Skills)
        {
            var owners = new[] { 0, 1, 2, 3 }.Where(id => catalog.CanUseSkill(skill.Id, id)).ToList();
            Assert.Single(owners);
            Assert.Equal(skill.ClassId, owners[0]);
        }

        var fireball = catalog.Skill(10021)!;
        Assert.Equal(405, fireball.Power);
        Assert.Equal(22, fireball.Mp);
        Assert.Equal(3.0, fireball.Cd, 3);
        Assert.Equal(9.0, fireball.Range, 3);
        Assert.Equal("fire", fireball.Fx);
        Assert.Equal(3000, fireball.CooldownMs);
    }

    [Fact]
    public void Shop_MerchantSellsSeedStockAtSeedPriceWith35PercentSell()
    {
        var catalog = Catalog;
        var merchant = catalog.Npc(7001)!;

        Assert.Equal("shop", merchant.Kind);
        Assert.Equal(0.35, merchant.BuyRatio, 3);

        // 정본 상인 재고: 물약 2종 + 장비 5종(가죽 상의·무쇠 장검·단궁·지팡이·원형 방패)
        var stock = catalog.ShopStock(merchant);
        Assert.Equal(new[] { 2001, 2002, 1003, 1001, 1004, 1005, 1002 }, stock.Select(row => row.Item.Id));

        var potion = stock.Single(row => row.Item.Id == 2001);
        Assert.Equal(10, potion.Price);
        Assert.Equal(4, potion.SellPrice);       // 10 × 0.35 = 3.5 → 4
        Assert.Equal(420, MvpCatalog.SellPrice(catalog.Item(1001)!)); // 1200 × 0.35
        Assert.Equal(0, MvpCatalog.SellPrice(catalog.Item(3003)!));   // price 0 은 판매 불가
    }

    [Fact]
    public void Npcs_HaveThreeKindsAndQuestPayload()
    {
        var catalog = Catalog;

        Assert.Equal(3, Bundle.Npcs.Count);
        Assert.Equal("shop", catalog.Npc(7001)!.Kind);
        Assert.Equal("quest", catalog.Npc(7002)!.Kind);
        Assert.Equal("talk", catalog.Npc(7003)!.Kind);

        var quest = catalog.Quest(9001)!;
        Assert.Equal(5001, quest.TargetMonster);
        Assert.Equal(5, quest.Count);
        Assert.Equal(180, quest.RewardGold);
        Assert.Equal(260, quest.RewardExp);
        Assert.Equal(7002, catalog.QuestGiver(9001)!.Id);
        Assert.Equal("촌장", catalog.QuestGiver(9001)!.Name);
    }

    [Fact]
    public void Map_HasPlazaTilesSpawnsAndPlayerStart()
    {
        var map = Bundle.Map;

        Assert.Equal("dawn_plaza", map.Code);
        Assert.Equal(16, map.Width);
        Assert.Equal(9, map.Height);
        Assert.Equal(64, map.TileSize);
        Assert.Equal(9, map.Rows.Count);
        Assert.Equal(7, map.PlayerX);
        Assert.Equal(5, map.PlayerY);

        // 범례 11종이 모두 16타일 아틀라스 안의 인덱스다.
        Assert.Equal(11, map.Legend.Count);
        Assert.All(map.Legend.Values, tile => Assert.InRange(tile, 0, 15));

        Assert.Equal(10, map.MonsterSpawns.Sum(s => s.Count));
        Assert.Equal(new[] { 5001, 5002, 5003, 5004, 5005 }, map.MonsterSpawns.Select(s => s.MonsterId).OrderBy(x => x));
        Assert.Equal(3, map.NpcSpawns.Count);
        Assert.Contains(map.NpcSpawns, s => s is { NpcId: 7001, X: 2, Y: 4 });
        Assert.Contains(map.NpcSpawns, s => s is { NpcId: 7002, X: 13, Y: 5 });
        Assert.Contains(map.NpcSpawns, s => s is { NpcId: 7003, X: 5, Y: 6 });

        var grid = map.TileGrid();
        Assert.Equal(map.Legend["T"], grid[0, 0]);
        Assert.Equal(map.Legend["P"], grid[2, 7]);
    }

    [Fact]
    public void Monsters_CarryMvpNumbers()
    {
        var catalog = Catalog;
        var wolf = catalog.Monster(5001)!;
        Assert.Equal("field_wolf", wolf.Code);
        Assert.Equal(8, wolf.Level);
        Assert.Equal(340, wolf.Hp);
        Assert.Equal(22, wolf.Atk);
        Assert.Equal(6, wolf.Def);
        Assert.Equal(2, wolf.Mdef);
        Assert.Equal(17, wolf.Exp);
        Assert.Equal(2, wolf.Gold);
        Assert.Equal(0.15, wolf.DropRate, 3);
        Assert.Equal(new[] { 3001 }, wolf.Drop);

        var golem = catalog.Monster(5005)!;
        Assert.Equal(22, golem.Level);
        Assert.Equal(1680, golem.Hp);
        Assert.Equal(18, golem.Mdef);
        Assert.Equal(0.03, golem.DropRate, 3);

        // 월드 템플릿에는 마법 방어·이동 속도·드롭 후보가 함께 실린다.
        var template = catalog.MonsterTemplates.Single(t => t.TemplateId == 5001);
        Assert.Equal(340, template.MaxHp);
        Assert.Equal(2, template.MagicDefense);
        Assert.Equal(1.6, template.MoveSpeed, 3);
        Assert.Equal(new[] { "gold_pouch" }, template.DropCodes);
    }

    [Fact]
    public void Derive_AppliesBaseStatsAndGrowth()
    {
        var knight = Catalog.Class(0)!;

        var level1 = MvpCatalog.Derive(knight, 1);
        Assert.Equal(180, level1.MaxHp);
        Assert.Equal(60, level1.MaxMp);
        Assert.Equal(22, level1.Attack);        // classes.base.atk 22
        Assert.Equal(6, level1.MagicAttack);    // classes.base.matk 6
        Assert.Equal(18, level1.Defense);       // classes.base.def 18
        Assert.Equal(10, level1.MagicDefense);  // classes.base.mdef 10
        Assert.Equal(71, level1.Accuracy);      // 50 + agi 10 × 2 + level 1
        Assert.Equal(50, level1.Evasion);       // 30 + agi 10 × 2

        var level10 = MvpCatalog.Derive(knight, 10);
        Assert.Equal(180 + 34 * 9, level10.MaxHp);
        Assert.Equal(60 + 6 * 9, level10.MaxMp);
        Assert.Equal(50, level10.Attack);       // 22 + growth.atk 3.1 × 9 = 49.9 → 50
        Assert.Equal(40, level10.Defense);      // 18 + growth.def 2.4 × 9 = 39.6 → 40
        Assert.Equal(28, level10.MagicAttack);  // 6 + growth.matk 2.48 × 9 = 28.32 → 28

        var withSword = MvpCatalog.Derive(knight, 1, gearAttack: 14, gearDefense: 9);
        Assert.Equal(36, withSword.Attack);
        Assert.Equal(27, withSword.Defense);
    }

    [Fact]
    public void Conversions_FollowTheSeedForLegacyCatalogs()
    {
        var catalog = Catalog;

        var items = catalog.ToItemDefinitions();
        Assert.Equal(10, items.Count);
        var sword = items.Single(i => i.Code == "iron_sword");
        Assert.Equal("weapon", sword.Slot);
        Assert.True(sword.Equippable);
        Assert.False(sword.UsableBy("archer"));
        Assert.True(sword.UsableBy("knight"));
        Assert.Equal("고급", sword.Grade);

        var armor = items.Single(i => i.Code == "leather_armor");
        Assert.Equal("chest", armor.Slot);

        var skills = catalog.ToSkillDefinitions();
        Assert.Equal(12, skills.Count);
        Assert.Equal("knight", skills.Single(s => s.Id == "10001").ClassId);
        Assert.Equal("aoe", skills.Single(s => s.Id == "10003").Kind);
        Assert.Equal("buff", skills.Single(s => s.Id == "10013").Kind);
        Assert.Equal("heal", skills.Single(s => s.Id == "10031").Kind);
        Assert.Equal(6.0, skills.Single(s => s.Id == "10001").Coefficient, 3);

        var classes = catalog.ToClassDefinitions();
        Assert.Equal(4, classes.Count);

        // 2026-12-09: 이동 격자는 world.json(256×192)이고 map-plaza 는 마을 상세 배치다.
        var map = catalog.ToMaps().Single();
        Assert.Equal(256, map.Width);
        Assert.Equal(192, map.Height);
        Assert.Equal("아르덴 대륙", map.Name);
    }

    [Fact]
    public void Dump_ReportsCountsAndFormulas()
    {
        var dump = Catalog.Dump();
        Assert.Equal("mvp", dump.Profile);
        Assert.Equal(new MvpCatalogCounts(4, 10, 5, 3, 12, 1), dump.Counts);
        Assert.Equal(10, dump.Spawns.Monsters);
        Assert.Equal(3, dump.Spawns.Npcs);
        Assert.Equal(7, dump.Spawns.PlayerX);
        Assert.Equal(5, dump.Spawns.PlayerY);
        Assert.Contains("round(60 * L^1.55)", dump.Formulas["expToNext"]);

        var json = MvpCatalogDump.ToJson(dump, indented: false);
        using var parsed = JsonDocument.Parse(json);
        Assert.Equal(4, parsed.RootElement.GetProperty("classes").GetArrayLength());
        Assert.Equal(12, parsed.RootElement.GetProperty("skills").GetArrayLength());
    }
}
