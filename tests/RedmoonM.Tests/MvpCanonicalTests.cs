using System.Text.Json;
using RedmoonM.Server.Mvp;
using RedmoonM.Server.Seeding;
using Xunit;

namespace RedmoonM.Tests;

/// <summary>
/// 정본(seed-mvp) 수치 고정 — 서버 시드가 정본과 다시 어긋나면 여기서 먼저 깨진다.
/// 값은 파일에서 읽은 것이 아니라 리터럴로 못 박는다(로더가 잘못 매핑해도 잡히게).
/// </summary>
public class MvpCanonicalTests
{
    private static readonly Lazy<MvpSeedBundle> LazyBundle = new(() =>
    {
        var directory = MvpSeedLoader.FindDirectory();
        Assert.NotNull(directory);
        return MvpSeedLoader.Load(directory!);
    });

    private static MvpSeedBundle Bundle => LazyBundle.Value;

    private static JsonDocument Seed(string file) =>
        JsonDocument.Parse(File.ReadAllText(Path.Combine(Bundle.Directory, file)));

    [Fact]
    public void MvpSeed_GoldAndDropRate_MatchCanonicalValues()
    {
        // 정본 골드: 들늑대 2 · 해골 병사 3 · 풀슬라임 2 · 오크 투사 4 · 돌 골렘 7
        var expectedGold = new Dictionary<int, int>
        {
            [5001] = 2,
            [5002] = 3,
            [5003] = 2,
            [5004] = 4,
            [5005] = 7,
        };

        // 정본 드롭률: 0.15 / 0.01 / 0.21 / 0.01 / 0.03
        var expectedDropRate = new Dictionary<int, double>
        {
            [5001] = 0.15,
            [5002] = 0.01,
            [5003] = 0.21,
            [5004] = 0.01,
            [5005] = 0.03,
        };

        Assert.Equal(new[] { 5001, 5002, 5003, 5004, 5005 }, Bundle.Monsters.Select(m => m.Id).OrderBy(x => x));

        foreach (var monster in Bundle.Monsters)
        {
            Assert.Equal(expectedGold[monster.Id], monster.Gold);
            Assert.Equal(expectedDropRate[monster.Id], monster.DropRate, 6);
        }

        // 로더 값이 파일 값과 다르면 여기서 잡는다(파일을 고치면 위 리터럴도 함께 고쳐야 한다).
        using var monsters = Seed("monsters.json");
        foreach (var row in monsters.RootElement.GetProperty("monsters").EnumerateArray())
        {
            var id = row.GetProperty("id").GetInt32();
            var loaded = Bundle.Monsters.Single(m => m.Id == id);
            Assert.Equal(expectedGold[id], row.GetProperty("gold").GetInt32());
            Assert.Equal(expectedDropRate[id], row.GetProperty("dropRate").GetDouble(), 6);
            Assert.Equal(loaded.Gold, row.GetProperty("gold").GetInt32());
            Assert.Equal(loaded.DropRate, row.GetProperty("dropRate").GetDouble(), 6);
        }

        // 월드 템플릿(실제 처치 보상 경로)도 같은 값을 쓴다.
        var templates = MvpSeedLoader.ToMonsterTemplates(Bundle);
        foreach (var template in templates)
        {
            Assert.Equal(expectedGold[template.TemplateId], template.GoldReward);
            Assert.Equal(expectedDropRate[template.TemplateId], template.DropChance, 6);
        }
    }

    [Fact]
    public void MvpSkill_PowerMatchesDpsRatio()
    {
        // 공격 스킬 9종(근접·원거리·마법·AoE). heal·buff 는 위력 0 이라 제외한다.
        var attackTypes = new[] { "melee", "ranged", "magic", "aoe" };
        var expectedPower = new Dictionary<int, int>
        {
            [10001] = 600,    // 강타 (기사)
            [10002] = 1200,   // 방패 밀치기 (기사)
            [10003] = 1656,   // 회전 베기 (기사, AoE)
            [10011] = 863,    // 조준 사격 (궁수)
            [10012] = 2222,   // 화살 세례 (궁수, AoE)
            [10021] = 405,    // 화염구 (마법사)
            [10022] = 810,    // 얼음 파편 (마법사)
            [10023] = 2025,   // 번개 창 (마법사)
            [10033] = 998,    // 심판의 빛 (사제)
        };

        var attackSkills = Bundle.Skills.Where(s => attackTypes.Contains(s.Type)).ToList();
        Assert.Equal(9, attackSkills.Count);
        Assert.Equal(expectedPower.Keys.OrderBy(x => x), attackSkills.Select(s => s.Id).OrderBy(x => x));

        var classById = Bundle.Classes.ToDictionary(c => c.Id);

        foreach (var skill in attackSkills)
        {
            Assert.Equal(expectedPower[skill.Id], skill.Power);
            Assert.True(skill.Cd > 0, $"{skill.Code}: cd 가 0 이면 DPS 비율을 볼 수 없다");

            var baseDps = 100.0 * MvpFormulas.AttackSpeed(classById[skill.ClassId].AtkSpeed);
            var ratio = skill.Type == "aoe" ? 1.15 : 1.25;
            var skillDps = skill.Power / skill.Cd;

            // power/cd ≥ 기본 공격 DPS × (1.25, AoE 1.15) — 반올림 여유 0.5%p
            Assert.True(skillDps >= baseDps * ratio * 0.995,
                $"{skill.Code}: power/cd={skillDps:0.###} < 기본DPS {baseDps:0.##} × {ratio} = {baseDps * ratio:0.###}");

            // 정본의 dpsRatio 필드가 스킬 종류와 일치한다.
            using var skills = Seed("skills.json");
            var row = skills.RootElement.GetProperty("skills").EnumerateArray()
                .Single(e => e.GetProperty("id").GetInt32() == skill.Id);
            Assert.Equal(ratio, row.GetProperty("dpsRatio").GetDouble(), 3);
        }
    }

    [Fact]
    public void World_Grid256x192_PortalsWalkable()
    {
        var world = Bundle.World;
        Assert.NotNull(world);

        Assert.Equal("world_01", world!.Id);
        Assert.Equal(256, world.Width);
        Assert.Equal(192, world.Height);
        Assert.Equal(32, world.TileSize);
        Assert.Equal(192, world.Grid.Count);
        Assert.All(world.Grid, row => Assert.Equal(256, row.Count));

        // 지형 범례 11종 밖의 타일은 없다.
        Assert.Equal(11, world.TerrainLegend.Count);
        Assert.All(world.Grid.SelectMany(row => row), tile => Assert.InRange(tile, 0, world.TerrainLegend.Count - 1));

        // 포털 양끝은 걷는 타일이어야 한다(존 이동이 막히지 않게).
        Assert.Equal(8, world.Portals.Count);
        foreach (var portal in world.Portals)
        {
            Assert.True(world.IsWalkable(portal.FromX, portal.FromY),
                $"{portal.Id}: from {portal.FromMap} ({portal.FromX},{portal.FromY}) tile={world.TileAt(portal.FromX, portal.FromY)}");
            Assert.True(world.IsWalkable(portal.ToX, portal.ToY),
                $"{portal.Id}: to {portal.ToMap} ({portal.ToX},{portal.ToY}) tile={world.TileAt(portal.ToX, portal.ToY)}");
        }

        // 마을 스폰 4곳도 걷는 타일 위에 있고, 가리키는 지역이 존재한다.
        Assert.Equal(4, world.Spawns.Count);
        foreach (var spawn in world.Spawns)
        {
            Assert.True(world.IsWalkable(spawn.X, spawn.Y),
                $"{spawn.Region}: ({spawn.X},{spawn.Y}) tile={world.TileAt(spawn.X, spawn.Y)}");
            Assert.NotNull(world.Region(spawn.Region));
        }

        // 지역 11곳(마을 4·강·바다·산·유적·섬·숲·호수)이 격자 안에 있다.
        Assert.Equal(11, world.Regions.Count);
        foreach (var region in world.Regions)
        {
            Assert.InRange(region.X, 0, world.Width - 1);
            Assert.InRange(region.Y, 0, world.Height - 1);
            Assert.InRange(region.X + region.W, 1, world.Width);
            Assert.InRange(region.Y + region.H, 1, world.Height);
        }

        // 정본 새벽 광장(지역 108,124 40×30) 안에 마을 스폰(128,140)이 들어간다.
        var plaza = world.Region("dawn_plaza")!;
        var plazaSpawn = world.Spawns.Single(s => s.Region == "dawn_plaza");
        Assert.InRange(plazaSpawn.X, plaza.X, plaza.X + plaza.W - 1);
        Assert.InRange(plazaSpawn.Y, plaza.Y, plaza.Y + plaza.H - 1);
    }

    /// <summary>
    /// C2: 몬스터 grade·expBase 가 실제 경험치로 소비된다 — 파일의 exp == expBase × 등급 배수이고,
    /// 로더·월드 템플릿(실제 처치 보상 경로)이 같은 값을 쓴다. 시드가 바뀌면 여기서 먼저 깨진다.
    /// </summary>
    [Fact]
    public void MonsterGradeAndExpBase_DriveTheExperienceReward()
    {
        using var doc = Seed("monsters.json");
        var templates = MvpSeedLoader.ToMonsterTemplates(Bundle).ToDictionary(t => t.TemplateId);

        foreach (var row in doc.RootElement.GetProperty("monsters").EnumerateArray())
        {
            var id = row.GetProperty("id").GetInt32();
            var grade = row.GetProperty("grade").GetString()!;
            var expBase = row.GetProperty("expBase").GetInt32();
            var exp = row.GetProperty("exp").GetInt32();

            var loaded = Bundle.Monsters.Single(m => m.Id == id);
            Assert.Equal(grade, loaded.Grade);
            Assert.Equal(expBase, loaded.ExpBase);
            Assert.Equal(exp, loaded.ExperienceReward);
            Assert.Equal(exp, MvpFormulas.ExpReward(expBase, MvpFormulas.GradeOf(grade)));
            Assert.Equal(exp, templates[id].ExpReward);
        }

        // 등급 배수 자체도 고정한다(정예 1.8 · 보스 4.0).
        Assert.Equal(1.0, MvpFormulas.GradeMultiplier(MvpMonsterGrade.Normal), 6);
        Assert.Equal(1.8, MvpFormulas.GradeMultiplier(MvpMonsterGrade.Elite), 6);
        Assert.Equal(4.0, MvpFormulas.GradeMultiplier(MvpMonsterGrade.Boss), 6);
        Assert.Equal(56, MvpFormulas.ExpReward(31, MvpMonsterGrade.Elite));
        Assert.Equal(316, MvpFormulas.ExpReward(79, MvpMonsterGrade.Boss));
    }

    /// <summary>
    /// C3: classes.base(atk·matk·def·mdef)·growth(matk) 가 파생식에 반영된다.
    /// 값은 파일에서 읽으므로 시드가 바뀌면 이 테스트가 먼저 깨진다.
    /// </summary>
    [Fact]
    public void ClassBaseStatsAndGrowth_DriveTheDerivedStats()
    {
        using var doc = Seed("classes.json");

        foreach (var row in doc.RootElement.GetProperty("classes").EnumerateArray())
        {
            var id = row.GetProperty("id").GetInt32();
            var cls = Bundle.Classes.Single(c => c.Id == id);
            var baseStats = row.GetProperty("base");
            var growth = row.GetProperty("growth");

            var baseAtk = baseStats.GetProperty("atk").GetInt32();
            var baseMatk = baseStats.GetProperty("matk").GetInt32();
            var baseDef = baseStats.GetProperty("def").GetInt32();
            var baseMdef = baseStats.GetProperty("mdef").GetInt32();
            var growthAtk = growth.GetProperty("atk").GetDouble();
            var growthMatk = growth.GetProperty("matk").GetDouble();
            var growthDef = growth.GetProperty("def").GetDouble();

            // 로더가 파일 값을 그대로 읽었는가
            Assert.Equal(baseAtk, cls.BaseAtk);
            Assert.Equal(baseMatk, cls.BaseMatk);
            Assert.Equal(baseDef, cls.BaseDef);
            Assert.Equal(baseMdef, cls.BaseMdef);
            Assert.Equal(growthMatk, cls.GrowthMatk, 6);

            // L1 은 base 그대로(장비 없음)
            var l1 = MvpCatalog.Derive(cls, 1);
            Assert.Equal(baseAtk, l1.Attack);
            Assert.Equal(baseMatk, l1.MagicAttack);
            Assert.Equal(baseDef, l1.Defense);
            Assert.Equal(baseMdef, l1.MagicDefense);

            // L10 은 base + growth × 9 (반올림)
            var l10 = MvpCatalog.Derive(cls, 10);
            Assert.Equal(Round(baseAtk + growthAtk * 9), l10.Attack);
            Assert.Equal(Round(baseMatk + growthMatk * 9), l10.MagicAttack);
            Assert.Equal(Round(baseDef + growthDef * 9), l10.Defense);
        }
    }

    /// <summary>
    /// C1: world.json 의 지역·포털·스폰이 런타임 월드(MvpWorld)로 그대로 옮겨졌는가.
    /// </summary>
    [Fact]
    public void World_PortalsRegionsAndSpawns_AreCarriedIntoTheRuntimeWorld()
    {
        var def = Bundle.World!;
        var world = new RedmoonM.Server.World.MvpWorld(def);

        Assert.Equal(def.Width, world.Width);
        Assert.Equal(def.Height, world.Height);
        Assert.Equal(def.Regions.Count, world.Regions.Count);

        foreach (var portal in def.Portals)
        {
            var carried = world.PortalFrom(portal.FromX, portal.FromY);
            Assert.NotNull(carried);
            Assert.Equal(portal.Id, carried!.Id);
            Assert.Equal(portal.ToMap, carried.ToMap);
            Assert.Equal(portal.ToX, carried.ToX);
            Assert.Equal(portal.ToY, carried.ToY);
        }

        foreach (var spawn in def.Spawns)
        {
            var point = world.SpawnFor(spawn.Region);
            Assert.NotNull(point);
            Assert.Equal(spawn.X, point!.Value.X);
            Assert.Equal(spawn.Y, point.Value.Y);
            Assert.True(world.IsWalkable(spawn.X, spawn.Y));
        }

        // 플라자 상세 배치를 시작 마을 지역 가운데에 얹는 규칙의 오프셋(16×9 ↔ 40×30).
        var (offsetX, offsetY) = world.RegionOffset("dawn_plaza", 16, 9);
        Assert.Equal(120, offsetX);
        Assert.Equal(134, offsetY);
    }

    private static int Round(double value) => (int)Math.Round(value, MidpointRounding.AwayFromZero);
}
