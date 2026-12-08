using RedmoonM.Server.Mvp;
using Xunit;

namespace RedmoonM.Tests;

/// <summary>
/// docs/13 §7 확정 수치 규격 단위 테스트. 경계값(L1·L60·방어 0·방어 120·치명타 상한)을 함께 고정한다.
/// </summary>
public class MvpFormulaTests
{
    [Theory]
    [InlineData(1, 60)]
    [InlineData(2, 176)]
    [InlineData(5, 727)]
    [InlineData(10, 2129)]
    [InlineData(30, 11687)]
    [InlineData(60, 34220)]
    public void ExpToNext_FollowsRound60TimesLToThe155(int level, int expected) =>
        Assert.Equal(expected, MvpFormulas.ExpToNext(level));

    [Fact]
    public void ExpToNext_NonPositiveLevel_IsZero()
    {
        Assert.Equal(0, MvpFormulas.ExpToNext(0));
        Assert.Equal(0, MvpFormulas.ExpToNext(-5));
    }

    [Fact]
    public void ExpCurve_IsMonotonicAndCapsAt60()
    {
        var total = 0;
        var previous = 0;
        for (var level = 1; level <= MvpFormulas.LevelCap; level++)
        {
            var value = MvpFormulas.ExpToNext(level);
            Assert.True(value > previous, $"L{level} exp {value} 가 L{level - 1} 보다 크지 않습니다");
            previous = value;
            total += value;
        }

        Assert.Equal(60, MvpFormulas.LevelCap);
        Assert.InRange(total, 800_000, 850_000); // 공식 합계 822,365 (문서의 "약 1.05M" 은 공식과 다른 추정치)
    }

    [Fact]
    public void PhysicalDamage_NoDefense_IsAttackTimesPower()
    {
        Assert.Equal(100, MvpFormulas.PhysicalDamage(100, 100, 0, 1.0));
        Assert.Equal(208, MvpFormulas.PhysicalDamage(100, 208, 0, 1.0));
    }

    [Fact]
    public void PhysicalDamage_Defense120_HalvesDamage()
    {
        Assert.Equal(50, MvpFormulas.PhysicalDamage(100, 100, 120, 1.0));
        Assert.Equal(25, MvpFormulas.PhysicalDamage(100, 100, 360, 1.0));
    }

    [Fact]
    public void PhysicalDamage_IsAtLeastOne()
    {
        Assert.Equal(1, MvpFormulas.PhysicalDamage(1, 10, 10_000, 0.9));
        Assert.Equal(1, MvpFormulas.PhysicalDamage(0, 100, 0, 0.9));
    }

    [Theory]
    [InlineData(0.0, 90)]   // rand 하한 0.9
    [InlineData(1.0, 110)]  // rand 상한 1.1
    public void PhysicalDamage_UsesRollRange(double unit, int expected) =>
        Assert.Equal(expected, MvpFormulas.PhysicalDamage(100, 100, 0, MvpFormulas.DamageRoll(unit)));

    [Fact]
    public void MagicDamage_Defense140_HalvesDamage()
    {
        Assert.Equal(100, MvpFormulas.MagicDamage(100, 100, 0, 1.0));
        Assert.Equal(50, MvpFormulas.MagicDamage(100, 100, 140, 1.0));
    }

    [Fact]
    public void MagicDamage_UsesItsOwnMitigationCurve()
    {
        // 같은 방어값이라도 마법은 mdef/(mdef+140) 곡선을 쓴다(물리와 다르다).
        Assert.NotEqual(MvpFormulas.PhysicalDamage(100, 100, 60, 1.0), MvpFormulas.MagicDamage(100, 100, 60, 1.0));
        Assert.Equal(70, MvpFormulas.MagicDamage(100, 100, 60, 1.0));
    }

    [Fact]
    public void SkillDamage_PicksPhysicalOrMagicByFlag()
    {
        Assert.Equal(MvpFormulas.PhysicalDamage(40, 150, 10, 1.0),
            MvpFormulas.SkillDamage(false, 40, 150, 10, 99, 1.0, false));
        Assert.Equal(MvpFormulas.MagicDamage(40, 150, 99, 1.0),
            MvpFormulas.SkillDamage(true, 40, 150, 10, 99, 1.0, false));
    }

    [Fact]
    public void Critical_MultipliesByOnePointFive()
    {
        var normal = MvpFormulas.PhysicalDamage(100, 100, 0, 1.0);
        var critical = MvpFormulas.PhysicalDamage(100, 100, 0, 1.0, critical: true);
        Assert.Equal(150, critical);
        Assert.Equal(normal * MvpFormulas.CriticalMultiplier, critical);
    }

    [Theory]
    [InlineData(0, 0.0)]
    [InlineData(10, 0.025)]
    [InlineData(100, 0.25)]
    [InlineData(140, 0.35)]   // 140/400 = 0.35 경계
    [InlineData(400, 0.35)]   // min(0.35, 1.0)
    [InlineData(1000, 0.35)]
    public void CriticalChance_IsMin35PercentOfAgiOver400(int agility, double expected) =>
        Assert.Equal(expected, MvpFormulas.CriticalChance(agility), 6);

    [Theory]
    [InlineData(1.0, 1.20)]
    [InlineData(1.15, 1.38)]
    [InlineData(0.9, 1.08)]
    [InlineData(0.95, 1.14)]
    public void AttackSpeed_IsBaseTimesOnePointTwo(double baseSpeed, double expected) =>
        Assert.Equal(expected, MvpFormulas.AttackSpeed(baseSpeed), 6);

    [Fact]
    public void AttackInterval_KnightIs833Ms()
    {
        Assert.Equal(833, MvpFormulas.AttackIntervalMs(1.0));
        Assert.Equal(0, MvpFormulas.AttackIntervalMs(0));
    }

    [Theory]
    [InlineData(0.0, 10)]    // 12 × 0.8 = 9.6 → 10
    [InlineData(0.5, 12)]
    [InlineData(1.0, 14)]    // 12 × 1.2 = 14.4 → 14
    public void GoldReward_UsesRollRange(double unit, int expected) =>
        Assert.Equal(expected, MvpFormulas.GoldReward(12, MvpFormulas.GoldRoll(unit)));

    [Fact]
    public void GoldReward_EliteAndBossMultipliers()
    {
        Assert.Equal(22, MvpFormulas.GoldReward(12, 1.0, MvpMonsterGrade.Elite)); // 21.6 → 22
        Assert.Equal(48, MvpFormulas.GoldReward(12, 1.0, MvpMonsterGrade.Boss));  // 48
        Assert.Equal(1, MvpFormulas.GoldReward(0, 0.8));
    }

    [Fact]
    public void Drop_UsesStrictlyLessThan()
    {
        Assert.True(MvpFormulas.RollDrop(0.25, 0.2499));
        Assert.False(MvpFormulas.RollDrop(0.25, 0.25));
        Assert.False(MvpFormulas.RollDrop(0.0, 0.0));
    }

    [Fact]
    public void Rolls_AreClampedToTheirRange()
    {
        Assert.Equal(0.9, MvpFormulas.DamageRoll(-1), 6);
        Assert.Equal(1.1, MvpFormulas.DamageRoll(2), 6);
        Assert.Equal(0.8, MvpFormulas.GoldRoll(-1), 6);
        Assert.Equal(1.2, MvpFormulas.GoldRoll(2), 6);
    }
}
