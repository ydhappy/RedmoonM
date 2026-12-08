using Xunit;

namespace RedmoonM.Tests;

using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using RedmoonM.Server;
using RedmoonM.Server.Combat;
using RedmoonM.Server.World;

public class CombatTests
{
    private static MonsterTemplate TestMonster() =>
        new(1, "테스트몹", 1, 30, 5, 0, 20, 15, "moon_shard", 1.0, 1, 5);

    private static async Task<(GameFixture Fixture, GameSession Session, Entity Monster)> SetupAsync(IRandom random)
    {
        var fixture = new GameFixture(random, new[] { TestMonster() });
        var session = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "fight01", "전사");
        var monster = Flow.NearestMonster(fixture.Core, session.Entity!);
        monster.X = session.Entity!.X + 1;
        monster.Y = session.Entity.Y;
        monster.Hp = monster.MaxHp;
        return (fixture, session, monster);
    }

    [Fact]
    public async Task Attack_ReducesTargetHitPoints()
    {
        var (fixture, session, monster) = await SetupAsync(new ScriptedRandom(new[] { 2 }, new[] { 0.9 }));
        using var _ = fixture;
        var before = monster.Hp;

        var outcome = await fixture.Core.AttackAsync(session, new AttackRequest(monster.Id, 1));

        Assert.NotNull(outcome);
        Assert.Equal(before - outcome!.Value.Damage, monster.Hp);
        Assert.True(outcome.Value.Damage > 0);
    }

    [Fact]
    public async Task Attack_OutOfRange_SendsErrorAndDoesNothing()
    {
        var (fixture, session, monster) = await SetupAsync(new ScriptedRandom(new[] { 2 }, new[] { 0.9 }));
        using var _ = fixture;
        monster.X = session.Entity!.X + 20;
        var before = monster.Hp;

        var outcome = await fixture.Core.AttackAsync(session, new AttackRequest(monster.Id, 1));

        Assert.Null(outcome);
        Assert.Equal(before, monster.Hp);
        Assert.True(session.PendingEvents.Count == 0);
    }

    [Fact]
    public async Task Attack_UnknownTarget_IsIgnored()
    {
        var (fixture, session, _) = await SetupAsync(new ScriptedRandom(new[] { 2 }, new[] { 0.9 }));
        using var __ = fixture;

        var outcome = await fixture.Core.AttackAsync(session, new AttackRequest(999_999, 1));

        Assert.Null(outcome);
    }

    [Fact]
    public async Task Kill_GrantsExperienceAndGold()
    {
        var (fixture, session, monster) = await SetupAsync(new ScriptedRandom(new[] { 2 }, new[] { 0.9 }));
        using var _ = fixture;
        monster.Hp = 1;

        var outcome = await fixture.Core.AttackAsync(session, new AttackRequest(monster.Id, 1));

        Assert.NotNull(outcome);
        Assert.True(outcome!.Value.Killed);
        Assert.True(session.Player!.Exp > 0);
        Assert.True(session.Player.Gold > 0);
        Assert.Contains(session.PendingEvents, e => e.Contains("처치"));
        Assert.False(monster.IsAlive);
    }

    [Fact]
    public async Task Kill_DropsItemIntoInventory()
    {
        var (fixture, session, monster) = await SetupAsync(new ScriptedRandom(new[] { 2 }, new[] { 0.9 }));
        using var _ = fixture;
        monster.Hp = 1;

        var outcome = await fixture.Core.AttackAsync(session, new AttackRequest(monster.Id, 1));
        Assert.Equal("moon_shard", outcome!.Value.DropItemCode);

        await using var db = fixture.NewDbContext();
        var stack = db.Inventory.Join(db.Items, i => i.ItemId, item => item.Id, (i, item) => new { i, item })
            .FirstOrDefault(x => x.i.CharacterId == session.Player!.CharacterId && x.item.Code == "moon_shard");
        Assert.NotNull(stack);
        Assert.True(stack!.i.Quantity >= 1);
    }

    [Fact]
    public async Task Kill_PersistsExperienceToDatabase()
    {
        var (fixture, session, monster) = await SetupAsync(new ScriptedRandom(new[] { 2 }, new[] { 0.9 }));
        using var _ = fixture;
        monster.Hp = 1;

        await fixture.Core.AttackAsync(session, new AttackRequest(monster.Id, 1));

        await using var db = fixture.NewDbContext();
        var row = db.Characters.Single(c => c.Id == session.Player!.CharacterId);
        Assert.True(row.Exp > 0 || row.Level > 1);
    }

    [Fact]
    public void Damage_IsAtLeastOneAgainstHeavyArmor()
    {
        var attacker = new Entity { Id = 1, Attack = 3, Name = "약한" };
        var target = new Entity { Id = 2, Defense = 99, Hp = 10, MaxHp = 10, Name = "단단한" };

        var damage = CombatSystem.ComputeDamage(attacker, target, new ScriptedRandom(new[] { 0 }, new[] { 0.9 }), out var critical);

        Assert.Equal(1, damage);
        Assert.False(critical);
    }

    [Fact]
    public void Damage_CriticalMultiplies()
    {
        var attacker = new Entity { Id = 1, Attack = 20, Name = "강한" };
        var target = new Entity { Id = 2, Defense = 0, Hp = 100, MaxHp = 100, Name = "약한" };

        var normal = CombatSystem.ComputeDamage(attacker, target, new ScriptedRandom(new[] { 0 }, new[] { 0.99 }), out var normalCrit);
        var critical = CombatSystem.ComputeDamage(attacker, target, new ScriptedRandom(new[] { 0 }, new[] { 0.01 }), out var crit);

        Assert.False(normalCrit);
        Assert.True(crit);
        Assert.True(critical > normal);
    }

    [Fact]
    public void Progression_LevelsUpAndRaisesMaxHp()
    {
        var player = new PlayerState { CharacterId = 1, Name = "레벨", MaxHp = 120, Hp = 120, MaxMp = 60, Exp = Progression.ExpForLevel(1) };

        var levels = Progression.ApplyLevelUps(player);

        Assert.Equal(1, levels);
        Assert.Equal(2, player.Level);
        Assert.Equal(132, player.MaxHp);
        Assert.Equal(player.MaxHp, player.Hp);
        Assert.True(player.Exp < Progression.ExpForLevel(2));
    }

    [Fact]
    public void Monster_RespawnsAfterItsTimer()
    {
        var world = new GameWorld(MapDefinition.Default, new[] { TestMonster() }, new ScriptedRandom());
        var monster = world.Entities.First(e => e.Kind == EntityKind.Monster);
        monster.Hp = 1;

        world.KillMonster(monster, 1000);
        Assert.False(monster.IsAlive);

        world.Tick(1000 + 4000);
        Assert.False(monster.IsAlive);

        world.Tick(1000 + 6000);
        Assert.True(monster.IsAlive);
        Assert.Equal(monster.MaxHp, monster.Hp);
    }
}
