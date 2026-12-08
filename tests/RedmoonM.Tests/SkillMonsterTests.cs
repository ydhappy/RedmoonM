using Microsoft.EntityFrameworkCore;
using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using RedmoonM.Server;
using RedmoonM.Server.Buffs;
using RedmoonM.Server.Catalogs;
using RedmoonM.Server.Combat;
using RedmoonM.Server.World;
using Xunit;

namespace RedmoonM.Tests;

public class SkillTests
{
    private static async Task<GameSession> ReadyAsync(GameCore core, string account, string character)
    {
        var session = await Flow.JoinAsync(core, new FakeTransport(), account, character);
        var monster = Flow.NearestMonster(core, session.Entity!);
        monster.X = session.Entity!.X + 1;
        monster.Y = session.Entity.Y;
        monster.Hp = monster.MaxHp;
        return session;
    }

    [Fact]
    public async Task Learn_FirstClassSkill_Succeeds()
    {
        using var fixture = new GameFixture();
        var session = await ReadyAsync(fixture.Core, "skill01", "습득");

        var result = await fixture.Core.LearnSkillAsync(session, new SkillLearnRequest("pikeman_good_01"));

        Assert.True(result!.Success, result.Message);
        Assert.Contains("pikeman_good_01", session.LearnedSkills);
        await using var db = fixture.NewDbContext();
        Assert.True(db.CharacterSkills.Any(s => s.CharacterId == session.Player!.CharacterId));
    }

    [Fact]
    public async Task Learn_SameSkillTwice_IsRejected()
    {
        using var fixture = new GameFixture();
        var session = await ReadyAsync(fixture.Core, "skill02", "중복습득");
        await fixture.Core.LearnSkillAsync(session, new SkillLearnRequest("pikeman_good_01"));

        var again = await fixture.Core.LearnSkillAsync(session, new SkillLearnRequest("pikeman_good_01"));

        Assert.False(again!.Success);
        Assert.Equal(ErrorCode.AlreadyLearned, again.Code);
    }

    [Fact]
    public async Task Learn_OtherClassSkill_IsRejected()
    {
        using var fixture = new GameFixture();
        var session = await ReadyAsync(fixture.Core, "skill03", "타직업");

        var result = await fixture.Core.LearnSkillAsync(session, new SkillLearnRequest("swordsman_good_01"));
        Assert.False(result!.Success);
        Assert.Equal(ErrorCode.RequirementNotMet, result.Code);
    }

    [Fact]
    public async Task Learn_LevelGate_IsEnforced()
    {
        using var fixture = new GameFixture();
        var session = await ReadyAsync(fixture.Core, "skill04", "레벨게이트");

        var result = await fixture.Core.LearnSkillAsync(session, new SkillLearnRequest("pikeman_good_03"));
        Assert.False(result!.Success);
        Assert.Equal(ErrorCode.RequirementNotMet, result.Code);
    }

    [Fact]
    public async Task Learn_SpiritGate_IsEnforced()
    {
        using var fixture = new GameFixture();
        var session = await ReadyAsync(fixture.Core, "skill05", "정신게이트");
        session.Player!.Level = 30;
        session.Player.Spr = 10;

        var result = await fixture.Core.LearnSkillAsync(session, new SkillLearnRequest("pikeman_good_03"));
        Assert.False(result!.Success);
        Assert.Equal(ErrorCode.NotEnoughSpirit, result.Code);
    }

    [Fact]
    public async Task Learn_HonorGate_BlocksNeutralCharacter()
    {
        using var fixture = new GameFixture();
        var session = await ReadyAsync(fixture.Core, "skill06", "명성게이트");
        session.Player!.Level = 30;
        session.Player.Spr = 60;
        session.Player.Honor = 0;

        var neutral = await fixture.Core.LearnSkillAsync(session, new SkillLearnRequest("pikeman_evil_03"));
        Assert.False(neutral!.Success);
        Assert.Equal(ErrorCode.HonorRestricted, neutral.Code);

        session.Player.Honor = -50;
        var evil = await fixture.Core.LearnSkillAsync(session, new SkillLearnRequest("pikeman_evil_03"));
        Assert.True(evil!.Success, evil.Message);
    }

    [Fact]
    public async Task Cast_AttackSkill_DamagesTargetAndConsumesMana()
    {
        using var fixture = new GameFixture();
        var session = await ReadyAsync(fixture.Core, "skill07", "공격스킬");
        session.Player!.Level = 30;
        session.Player.Spr = 60;
        session.Player.Honor = -50;
        var learn = await fixture.Core.LearnSkillAsync(session, new SkillLearnRequest("pikeman_evil_04"));
        Assert.True(learn!.Success, learn.Message);

        var monster = Flow.NearestMonster(fixture.Core, session.Entity!);
        var hpBefore = monster.Hp;
        var mpBefore = session.Player.Mp;

        session.Player.MaxMp = 2000;
        session.Player.Mp = 2000;
        mpBefore = session.Player.Mp;

        var result = await fixture.Core.CastSkillAsync(session,
            new SkillCastRequest("pikeman_evil_04", monster.Id, 0, 0, 1));

        Assert.True(result!.Success, result.Message);
        Assert.True(monster.Hp < hpBefore, $"hp {hpBefore}->{monster.Hp}");
        Assert.Equal(mpBefore - SkillCatalog.Find("pikeman_evil_04")!.MpCost, session.Player.Mp);
        Assert.Equal(result.Damage, result.TotalDamageOrZero());
    }

    [Fact]
    public async Task Cast_Twice_IsOnCooldown()
    {
        using var fixture = new GameFixture();
        var session = await ReadyAsync(fixture.Core, "skill08", "쿨다운");
        session.Player!.Level = 30;
        session.Player.Spr = 60;
        session.Player.Honor = -50;
        await fixture.Core.LearnSkillAsync(session, new SkillLearnRequest("pikeman_evil_04"));
        session.Player.MaxMp = 2000;
        session.Player.Mp = 2000;
        var monster = Flow.NearestMonster(fixture.Core, session.Entity!);

        await fixture.Core.CastSkillAsync(session, new SkillCastRequest("pikeman_evil_04", monster.Id, 0, 0, 1));
        var second = await fixture.Core.CastSkillAsync(session, new SkillCastRequest("pikeman_evil_04", monster.Id, 0, 0, 2));

        Assert.False(second!.Success);
        Assert.Equal(ErrorCode.OnCooldown, second.Code);
    }

    [Fact]
    public async Task Cast_WithoutMana_IsRejected()
    {
        using var fixture = new GameFixture();
        var session = await ReadyAsync(fixture.Core, "skill09", "마나부족");
        session.Player!.Level = 30;
        session.Player.Spr = 60;
        session.Player.Honor = -50;
        await fixture.Core.LearnSkillAsync(session, new SkillLearnRequest("pikeman_evil_04"));
        session.Player.Mp = 0;
        var monster = Flow.NearestMonster(fixture.Core, session.Entity!);

        var result = await fixture.Core.CastSkillAsync(session, new SkillCastRequest("pikeman_evil_04", monster.Id, 0, 0, 1));
        Assert.False(result!.Success);
        Assert.Equal(ErrorCode.NotEnoughMp, result.Code);
    }

    [Fact]
    public async Task Cast_UnlearnedSkill_IsRejected()
    {
        using var fixture = new GameFixture();
        var session = await ReadyAsync(fixture.Core, "skill10", "미습득");

        var result = await fixture.Core.CastSkillAsync(session, new SkillCastRequest("pikeman_good_01", 0, 0, 0, 1));
        Assert.False(result!.Success);
        Assert.Equal(ErrorCode.RequirementNotMet, result.Code);
    }

    [Fact]
    public async Task AreaSkill_HitsEveryMonsterInTheRadius()
    {
        using var fixture = new GameFixture();
        var session = await ReadyAsync(fixture.Core, "skill11", "광역");
        session.Player!.Level = 45;
        session.Player.Spr = 80;
        session.Player.MaxMp = 2000;
        session.Player.Mp = 2000;
        session.Player.Honor = -100; // evil area skill: honor must be at or below its gate
        var area = SkillCatalog.ForClass("pikeman")
            .First(s => s.Kind == "aoe" && s.UnlockLevel <= 45 && s.Alignment == "evil");
        var learned = await fixture.Core.LearnSkillAsync(session, new SkillLearnRequest(area.Id));
        Assert.True(learned!.Success, learned.Message);

        var target = session.Entity!;
        lock (typeof(GameCore))
        {
            fixture.Core.World.SpawnMonster(MonsterTemplate.Default[0], target.X + 1, target.Y);
            fixture.Core.World.SpawnMonster(MonsterTemplate.Default[0], target.X + 2, target.Y);
        }

        var result = await fixture.Core.CastSkillAsync(session,
            new SkillCastRequest(area.Id, 0, target.X + 1, target.Y, 1));

        Assert.True(result!.Success, result.Message);
        Assert.True(result.TargetsHit >= 2, $"targets hit: {result.TargetsHit}");
    }

    [Fact]
    public async Task Buff_ExpiresAndIsRemovedByTheTick()
    {
        using var fixture = new GameFixture();
        var session = await ReadyAsync(fixture.Core, "skill12", "버프");
        await fixture.Core.LearnSkillAsync(session, new SkillLearnRequest("pikeman_good_01"));

        var cast = await fixture.Core.CastSkillAsync(session, new SkillCastRequest("pikeman_good_01", session.Entity!.Id, 0, 0, 1));
        Assert.True(cast!.Success, cast.Message);
        Assert.NotEmpty(session.Effects);
        Assert.True(session.EffectAttackDelta > 0);

        // Move the effect into the past: the tick must drop it and restore the deltas.
        var effect = session.Effects[0];
        session.Effects.Clear();
        session.Effects.Add(new ActiveEffect(999, effect.Name, effect.SkillId, false,
            ServerMetrics.NowMs() - effect.DurationMs - 1000, effect.DurationMs, effect.AttackDelta));

        fixture.Core.Tick(ServerMetrics.NowMs());

        Assert.Empty(session.Effects);
        Assert.Equal(0, session.EffectAttackDelta);
    }
}

public class MonsterAiTests
{
    private static MonsterTemplate Aggressive() =>
        new(7, "시험용 늑대", 1, 40, 7, 1, 10, 5, "moon_shard", 0.5, 1, 5, AggroRadius: 6, AttackIntervalSeconds: 0.1);

    [Fact]
    public void Monster_AggroesAndChasesAPlayer()
    {
        var world = new GameWorld(MapDefinition.Default, new[] { Aggressive() }, new ScriptedRandom());
        var monster = world.Entities.First(e => e.Kind == EntityKind.Monster);
        var player = world.AddPlayer("사냥꾼", 1, 1, Guid.NewGuid(), monster.X + 3, monster.Y, 100, 100, 50, 50, 1);

        var before = monster.DistanceTo(player);
        world.Tick(1000);

        Assert.Equal(player.Id, monster.TargetEntityId);
        Assert.True(monster.DistanceTo(player) < before);
    }

    [Fact]
    public void Monster_AttacksWhenAdjacent_AndRaisesAnEvent()
    {
        var world = new GameWorld(MapDefinition.Default, new[] { Aggressive() }, new ScriptedRandom());
        var monster = world.Entities.First(e => e.Kind == EntityKind.Monster);
        var player = world.AddPlayer("피해자", 1, 1, Guid.NewGuid(), monster.X + 1, monster.Y, 100, 100, 50, 50, 1);

        world.Tick(1000);

        Assert.True(player.Hp < 100);
        var events = world.DrainEvents();
        Assert.Contains(events, e => e.Kind == WorldEventKind.MonsterAttack && e.TargetEntityId == player.Id);
    }

    [Fact]
    public void Monster_LeashesBackToItsSpawnWhenThePlayerRunsAway()
    {
        var world = new GameWorld(MapDefinition.Default, new[] { Aggressive() }, new ScriptedRandom());
        var monster = world.Entities.First(e => e.Kind == EntityKind.Monster);
        var homeX = monster.HomeX;
        var homeY = monster.HomeY;
        var player = world.AddPlayer("도망자", 1, 1, Guid.NewGuid(), monster.X + 2, monster.Y, 100, 100, 50, 50, 1);

        world.Tick(1000);
        Assert.Equal(player.Id, monster.TargetEntityId);

        // Teleport far outside the leash: the monster loses the target and walks home.
        world.Teleport(player, homeX + 60, homeY + 60);
        world.Tick(2000);
        Assert.Equal(0, monster.TargetEntityId);

        for (var i = 0; i < 30; i++)
        {
            world.Tick(3000 + i);
        }

        Assert.Equal(homeX, monster.X);
        Assert.Equal(homeY, monster.Y);
    }

    [Fact]
    public void Boss_SweepsTheAreaAndHitsEveryNearbyPlayer()
    {
        var bossTemplate = MonsterTemplate.Default.Single(t => t.IsBoss);
        var world = new GameWorld(MapDefinition.Default, new[] { bossTemplate }, new ScriptedRandom());
        var boss = world.Entities.First(e => e.Kind == EntityKind.Monster && e.IsBoss);
        var near1 = world.AddPlayer("근접1", 1, 1, Guid.NewGuid(), boss.X + 1, boss.Y, 200, 200, 50, 50, 10);
        var near2 = world.AddPlayer("근접2", 2, 2, Guid.NewGuid(), boss.X, boss.Y + 2, 200, 200, 50, 50, 10);
        var far = world.AddPlayer("원거리", 3, 3, Guid.NewGuid(), boss.X + 40, boss.Y + 40, 200, 200, 50, 50, 10);

        boss.NextSpecialAtMs = 0;
        world.TickBoss(boss, 1000, 4, 8000);

        Assert.True(near1.Hp < 200);
        Assert.True(near2.Hp < 200);
        Assert.Equal(200, far.Hp);
        Assert.Contains(world.DrainEvents(), e => e.Kind == WorldEventKind.BossAoe);
    }

    [Fact]
    public void Respawn_BringsTheMonsterBackAtItsHomeTile()
    {
        var world = new GameWorld(MapDefinition.Default, new[] { Aggressive() }, new ScriptedRandom());
        var monster = world.Entities.First(e => e.Kind == EntityKind.Monster);
        world.Teleport(monster, monster.HomeX + 5, monster.HomeY + 5);
        world.KillMonster(monster, 1000);

        world.Tick(1000 + 6000);

        Assert.True(monster.IsAlive);
        Assert.Equal(monster.HomeX, monster.X);
        Assert.Equal(monster.HomeY, monster.Y);
    }
}

internal static class SkillCastExtensions
{
    /// <summary>Damage is reported through the result's Damage field.</summary>
    public static int TotalDamageOrZero(this SkillCastResult result) => result.Damage;
}
