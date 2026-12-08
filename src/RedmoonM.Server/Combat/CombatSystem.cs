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
    public const double CriticalChance = 0.15;
    public const double CriticalMultiplier = 1.6;

    public static bool InRange(Entity attacker, Entity target) => attacker.DistanceTo(target) <= AttackRange;

    /// <summary>damage = max(1, attack + roll - defense), doubled-ish on a critical.</summary>
    public static int ComputeDamage(Entity attacker, Entity target, IRandom random, out bool critical)
    {
        var roll = random.Next(0, 5);
        var baseDamage = attacker.Attack + roll - target.Defense;
        critical = random.NextDouble() < CriticalChance;
        var damage = critical ? (int)Math.Round(baseDamage * CriticalMultiplier) : baseDamage;
        return Math.Max(1, damage);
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
    public static int ExpForLevel(int level) => 50 + (level - 1) * 40;
}
