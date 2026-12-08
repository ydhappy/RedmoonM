namespace RedmoonM.Server.Mvp;

/// <summary>몬스터 등급. 골드·경험치 배수(정예 ×1.8, 보스 ×4.0)에 쓴다(docs/13 §7.4).</summary>
public enum MvpMonsterGrade
{
    Normal = 0,
    Elite = 1,
    Boss = 2,
}

/// <summary>
/// MVP 수치 규격(docs/13 §7, 2026-12-08 확정). 모든 함수는 순수 계산이며 난수는 인자로 받는다.
/// 문서의 "예:" 값(L10=2,120 등)은 공식과 맞지 않는 반올림 예시라 공식을 정본으로 삼았다
/// (공식 L10 = round(60×10^1.55) = 2,129). docs/17-서버-MVP-매칭.md §5 에 차이를 적어 두었다.
/// </summary>
public static class MvpFormulas
{
    public const int LevelCap = 60;

    /// <summary>expToNext(L) = round(60 × L^1.55). L&lt;1 이면 0.</summary>
    public static int ExpToNext(int level) =>
        level < 1 ? 0 : (int)Math.Round(60.0 * Math.Pow(level, 1.55), MidpointRounding.AwayFromZero);

    /// <summary>
    /// 물리 피해 `max(1, atk × power/100 × (1 − def/(def+120)) × rand(0.9,1.1))`.
    /// <paramref name="roll"/> 은 rand(0.9,1.1) 결과, 치명타면 ×1.5 를 먼저 곱하고 마지막에 반올림한다.
    /// </summary>
    public static int PhysicalDamage(double attack, double power, int defense, double roll, bool critical = false)
    {
        var mitigation = 1.0 - defense / (double)(defense + 120);
        return Finish(attack * (power / 100.0) * mitigation * roll, critical);
    }

    /// <summary>마법 피해 `max(1, matk × power/100 × (1 − mdef/(mdef+140)) × rand(0.9,1.1))`.</summary>
    public static int MagicDamage(double magicAttack, double power, int magicDefense, double roll, bool critical = false)
    {
        var mitigation = 1.0 - magicDefense / (double)(magicDefense + 140);
        return Finish(magicAttack * (power / 100.0) * mitigation * roll, critical);
    }

    /// <summary>스킬 power 를 종류에 따라 물리/마법으로 계산한다(기본 공격 power = 100).</summary>
    public static int SkillDamage(bool magic, double attack, double power, int defense, int magicDefense, double roll, bool critical)
        => magic
            ? MagicDamage(attack, power, magicDefense, roll, critical)
            : PhysicalDamage(attack, power, defense, roll, critical);

    /// <summary>attacksPerSec = baseAtkSpeed × 1.2 (기사 1.20 / 궁수 1.38 / 마법사 1.08 / 사제 1.14).</summary>
    public static double AttackSpeed(double baseAtkSpeed) => baseAtkSpeed * 1.2;

    /// <summary>기본 공격 사이 최소 간격(ms). 공격 속도가 0 이하이면 0.</summary>
    public static int AttackIntervalMs(double baseAtkSpeed)
    {
        var perSecond = AttackSpeed(baseAtkSpeed);
        return perSecond <= 0 ? 0 : (int)Math.Round(1000.0 / perSecond);
    }

    /// <summary>치명타 확률 = min(0.35, agi/400).</summary>
    public static double CriticalChance(int agility) => Math.Min(0.35, Math.Max(0, agility) / 400.0);

    /// <summary>치명타 피해 배수 ×1.5.</summary>
    public const double CriticalMultiplier = 1.5;

    /// <summary>드롭 판정: rand(0,1) &lt; dropRate.</summary>
    public static bool RollDrop(double dropRate, double roll) => roll < dropRate;

    /// <summary>seed grade 문자열(normal·elite·boss) → 등급. 모르는 값은 일반.</summary>
    public static MvpMonsterGrade GradeOf(string? grade) => (grade ?? string.Empty).Trim().ToLowerInvariant() switch
    {
        "elite" => MvpMonsterGrade.Elite,
        "boss" => MvpMonsterGrade.Boss,
        _ => MvpMonsterGrade.Normal,
    };

    /// <summary>등급 배수: 일반 1.0 · 정예 1.8 · 보스 4.0 (골드와 같다).</summary>
    public static double GradeMultiplier(MvpMonsterGrade grade) => grade switch
    {
        MvpMonsterGrade.Elite => 1.8,
        MvpMonsterGrade.Boss => 4.0,
        _ => 1.0,
    };

    /// <summary>
    /// 경험치 = expBase × 등급 배수(반올림, 최소 1). 정본 monsters.json 의 <c>exp</c> 는
    /// 이미 이 값으로 적혀 있다(들늑대 17 · 해골 병사 31×1.8=56 · 돌 골렘 79×4=316).
    /// </summary>
    public static int ExpReward(int expBase, MvpMonsterGrade grade = MvpMonsterGrade.Normal)
    {
        if (expBase <= 0)
        {
            return 0;
        }

        return Math.Max(1, (int)Math.Round(expBase * GradeMultiplier(grade), MidpointRounding.AwayFromZero));
    }

    /// <summary>몬스터 gold × rand(0.8,1.2), 정예 ×1.8, 보스 ×4.0 (반올림, 최소 1).</summary>
    public static int GoldReward(int gold, double roll, MvpMonsterGrade grade = MvpMonsterGrade.Normal)
    {
        return Math.Max(1, (int)Math.Round(gold * roll * GradeMultiplier(grade), MidpointRounding.AwayFromZero));
    }

    /// <summary>rand(0.9,1.1). <paramref name="unit"/> 는 rand(0,1) 값.</summary>
    public static double DamageRoll(double unit) => 0.9 + Math.Clamp(unit, 0.0, 1.0) * 0.2;

    /// <summary>rand(0.8,1.2). <paramref name="unit"/> 는 rand(0,1) 값.</summary>
    public static double GoldRoll(double unit) => 0.8 + Math.Clamp(unit, 0.0, 1.0) * 0.4;

    private static int Finish(double raw, bool critical)
    {
        var value = critical ? raw * CriticalMultiplier : raw;
        return Math.Max(1, (int)Math.Round(value, MidpointRounding.AwayFromZero));
    }
}
