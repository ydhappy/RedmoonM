using RedmoonM.Server.Catalogs;

namespace RedmoonM.Server.Stats;

/// <summary>Derived combat values of a character, recomputed when stats or equipment change.</summary>
public readonly record struct DerivedStats(int AttackPhysical, int AttackMagic, int Defense, int Accuracy, int Evasion);

/// <summary>
/// Stat → combat formulas. The seed fixes the stat names and the growth table; these formulas are
/// this server's own design (they are marked 설계값 in docs/06 and docs/08).
/// </summary>
public static class StatFormulas
{
    public const int BaseStat = 10;
    public const int PointsPerLevel = 3;

    public static DerivedStats Compute(int str, int spr, int dex, int pow, int level, IEnumerable<(int Attack, int Defense)> equipment, int buffAttack = 0, int buffDefense = 0)
    {
        var weaponAttack = 0;
        var armorDefense = 0;
        foreach (var (gearAttack, gearDefense) in equipment)
        {
            weaponAttack += gearAttack;
            armorDefense += gearDefense;
        }

        var attackPhysical = (int)Math.Round(str * 1.2 + pow * 0.5 + level * 0.8) + weaponAttack + buffAttack;
        var attackMagic = (int)Math.Round(spr * 1.5 + pow * 0.5 + level * 0.6) + weaponAttack / 2 + buffAttack;
        var defense = (int)Math.Round(pow * 0.6 + dex * 0.3 + level * 0.4) + armorDefense + buffDefense;

        return new DerivedStats(
            Math.Max(1, attackPhysical),
            Math.Max(1, attackMagic),
            Math.Max(0, defense),
            50 + dex * 2 + level,
            30 + dex * 2);
    }

    /// <summary>Magic-users (invoker/shaman) cast with 정신, everyone else with 근력.</summary>
    public static bool UsesMagic(byte classId) => classId is 4 or 5;

    public static string ClassId(byte classId) => ClassCatalog.ById(classId).ClassId;
}
