namespace RedmoonM.Server.Buffs;

/// <summary>
/// One buff or debuff on a character. Effects tick once per second while active and are removed
/// when they expire; the server owns their lifetime, the client only draws the list.
/// </summary>
public sealed class ActiveEffect
{
    public ActiveEffect(
        int id,
        string name,
        string skillId,
        bool isDebuff,
        long nowMs,
        int durationMs,
        int attackDelta = 0,
        int defenseDelta = 0,
        int hpPerTick = 0,
        int moveDelta = 0)
    {
        Id = id;
        Name = name;
        SkillId = skillId;
        IsDebuff = isDebuff;
        DurationMs = Math.Max(1000, durationMs);
        ExpiresAtMs = nowMs + DurationMs;
        NextTickAtMs = nowMs + 1000;
        AttackDelta = attackDelta;
        DefenseDelta = defenseDelta;
        HpPerTick = hpPerTick;
        MoveDelta = moveDelta;
    }

    public int Id { get; }
    public string Name { get; }
    public string SkillId { get; }
    public bool IsDebuff { get; }
    public int DurationMs { get; }
    public long ExpiresAtMs { get; }
    public long NextTickAtMs { get; set; }
    public int AttackDelta { get; }
    public int DefenseDelta { get; }
    public int HpPerTick { get; }
    public int MoveDelta { get; }

    /// <summary>Whole seconds left, for the packet.</summary>
    public int RemainingMs(long nowMs) => (int)Math.Max(0, ExpiresAtMs - nowMs);

    public int TicksLeft(long nowMs) => (int)Math.Max(0, (ExpiresAtMs - nowMs) / 1000);

    public bool IsExpired(long nowMs) => nowMs >= ExpiresAtMs;
}

/// <summary>What a skill applies when it is a buff or debuff (design values, per kind).</summary>
public readonly record struct EffectProfile(int DurationMs, int AttackDelta, int DefenseDelta, int HpPerTick, int MoveDelta);

public static class EffectProfiles
{
    /// <summary>Buffs scale with the skill's coefficient, debuffs are fixed per kind.</summary>
    public static EffectProfile For(double coefficient, bool isDebuff)
    {
        if (isDebuff)
        {
            return new EffectProfile(
                DurationMs: 8000,
                AttackDelta: -(int)Math.Round(8 * coefficient),
                DefenseDelta: -(int)Math.Round(6 * coefficient),
                HpPerTick: -(int)Math.Round(4 * coefficient),
                MoveDelta: 0);
        }

        return new EffectProfile(
            DurationMs: 12000,
            AttackDelta: (int)Math.Round(10 * coefficient),
            DefenseDelta: (int)Math.Round(8 * coefficient),
            HpPerTick: 0,
            MoveDelta: 0);
    }
}
