using RedmoonM.Server.World;

namespace RedmoonM.Server.Combat;

public readonly record struct CombatOutcome(
    int Damage,
    bool Critical,
    bool Killed,
    int ExpGained,
    int GoldGained,
    string? DropItemCode);

/// <summary>Deterministic melee damage and reward rules.</summary>
public static class CombatSystem
{
    public const int AttackRange = 3;
    public const int SkillRange = 8;
    public const int AreaRadius = 3;
    public const double CriticalChance = 0.15;
    public const double CriticalMultiplier = 1.6;

    public static bool InRange(Entity attacker, Entity target) => attacker.DistanceTo(target) <= AttackRange;

    public static bool InSkillRange(Entity attacker, Entity target) => attacker.DistanceTo(target) <= SkillRange;

    /// <summary>damage = max(1, attack + roll - defense), doubled-ish on a critical.</summary>
    public static int ComputeDamage(Entity attacker, Entity target, IRandom random, out bool critical) =>
        ComputeAttack(attacker.Attack, target.Defense, random, out critical);

    /// <summary>Same rule as <see cref="ComputeDamage"/> for values that are not entities (skills, bosses).</summary>
    public static int ComputeAttack(int attack, int defense, IRandom random, out bool critical)
    {
        var roll = random.Next(0, 5);
        var baseDamage = attack + roll - defense;
        critical = random.NextDouble() < CriticalChance;
        var damage = critical ? (int)Math.Round(baseDamage * CriticalMultiplier) : baseDamage;
        return Math.Max(1, damage);
    }

    /// <summary>
    /// Skill damage: attack value × coefficient, magic skills ignore half the defense
    /// (seed design: 정신 공격은 기골을 무시).
    /// </summary>
    public static int ComputeSkillDamage(int attack, double coefficient, int targetDefense, bool magic, IRandom random, out bool critical)
    {
        var effectiveDefense = magic ? targetDefense / 2 : targetDefense;
        var attacker = Math.Max(1, (int)Math.Round(attack * coefficient));
        return ComputeAttack(attacker, effectiveDefense, random, out critical);
    }

    /// <summary>
    /// Hit chance: a missed swing deals no damage. Accuracy comes from DEX, evasion from the target.
    /// </summary>
    public static bool RollHit(int accuracy, int evasion, IRandom random)
    {
        var missChance = Math.Clamp(25 + evasion - accuracy, 5, 45);
        return random.Next(0, 100) >= missChance;
    }

    /// <summary>Applies one attack, killing the target when its HP reaches zero and rolling rewards.</summary>
    public static CombatOutcome ApplyAttack(Entity attacker, Entity target, IRandom random)
    {
        var damage = ComputeDamage(attacker, target, random, out var critical);
        target.Hp = Math.Max(0, target.Hp - damage);

        if (target.Hp > 0)
        {
            return new CombatOutcome(damage, critical, false, 0, 0, null);
        }

        var exp = target.Kind == EntityKind.Monster ? 5 + target.Level * 8 : 0;
        var gold = target.Kind == EntityKind.Monster ? random.Next(3, 10) + target.Level * 3 : 0;
        return new CombatOutcome(damage, critical, true, exp, gold, null);
    }

    /// <summary>Experience needed to reach the next level.</summary>
    /// <summary>다음 레벨까지 필요한 경험치. seed/progression.json 의 곡선을 따른다.</summary>
    public static int ExpForLevel(int level) => Seeding.SeedWorld.Exp.ExpToNext(level);

    /// <summary>Death penalty: 3% of the experience banked towards the next level (design value).</summary>
    public static int DeathPenalty(int currentExp) => (int)Math.Round(currentExp * 0.03);
}
