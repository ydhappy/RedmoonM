using RedmoonM.Server.Combat;

namespace RedmoonM.Server;

/// <summary>Experience and level rules, kept separate so they can be unit tested directly.</summary>
public static class Progression
{
    public static int ExpForLevel(int level) => CombatSystem.ExpForLevel(level);

    /// <summary>
    /// 경험치를 더하고 레벨업을 계산한다(순수 함수). DB 행(Level·Exp)처럼 레벨과 경험치를 따로
    /// 들고 있는 값에도 그대로 쓸 수 있어, 사냥 보상의 원자적 적용(B5)이 같은 규칙을 공유한다.
    /// </summary>
    public static (int Level, int Exp, int Levels) AddExp(int level, int exp, int gain, int maxLevel = 0)
    {
        var cap = maxLevel > 0 ? maxLevel : Seeding.SeedWorld.Exp.LevelCap;
        var newLevel = Math.Max(1, level);
        var newExp = Math.Max(0, exp) + Math.Max(0, gain);
        var levels = 0;

        while (newLevel < cap && ExpForLevel(newLevel) > 0 && newExp >= ExpForLevel(newLevel))
        {
            newExp -= ExpForLevel(newLevel);
            newLevel++;
            levels++;
        }

        return (newLevel, newExp, levels);
    }

    /// <summary>Consumes experience and applies level ups, raising max HP/MP and refilling.</summary>
    public static int ApplyLevelUps(PlayerState player, int maxLevel = 0)
    {
        var (level, exp, levels) = AddExp(player.Level, player.Exp, 0, maxLevel);
        player.Level = level;
        player.Exp = exp;

        for (var i = 0; i < levels; i++)
        {
            player.MaxHp += Math.Max(1, player.GrowthHp);
            player.MaxMp += Math.Max(0, player.GrowthMp);
        }

        if (levels > 0)
        {
            player.Hp = player.MaxHp;
        }

        return levels;
    }
}
