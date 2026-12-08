using RedmoonM.Server.Combat;

namespace RedmoonM.Server;

/// <summary>Experience and level rules, kept separate so they can be unit tested directly.</summary>
public static class Progression
{
    public static int ExpForLevel(int level) => CombatSystem.ExpForLevel(level);

    /// <summary>Consumes experience and applies level ups, raising max HP/MP and refilling.</summary>
    public static int ApplyLevelUps(PlayerState player, int maxLevel = 0)
    {
        var levels = 0;
        var cap = maxLevel > 0 ? maxLevel : Seeding.SeedWorld.Exp.LevelCap;
        while (player.Level < cap && ExpForLevel(player.Level) > 0 && player.Exp >= ExpForLevel(player.Level))
        {
            player.Exp -= ExpForLevel(player.Level);
            player.Level++;
            player.MaxHp += Math.Max(1, player.GrowthHp);
            player.MaxMp += Math.Max(0, player.GrowthMp);
            player.Hp = player.MaxHp;
            levels++;
        }

        return levels;
    }
}
