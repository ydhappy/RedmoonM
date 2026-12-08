using Microsoft.EntityFrameworkCore;
using RedmoonM.Persistence;
using RedmoonM.Persistence.Entities;
using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using RedmoonM.Server.Buffs;
using RedmoonM.Server.Catalogs;
using RedmoonM.Server.Combat;
using RedmoonM.Server.Stats;
using RedmoonM.Server.World;

namespace RedmoonM.Server;

/// <summary>Skills: catalogue, learning, casting, buffs and debuffs.</summary>
public sealed partial class GameCore
{
    private static readonly Dictionary<string, int> _nextEffectId = new(StringComparer.Ordinal);
    private static int _effectIdCounter;

    // ---------------------------------------------------------------- list / learn

    public Task<SkillListResponse?> SkillListAsync(GameSession session, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.SkillList))
        {
            return Task.FromResult<SkillListResponse?>(null);
        }

        var player = session.Player!;
        var classId = ClassCatalog.ById(player.Class).ClassId;
        var skills = SkillCatalog.ForClass(classId)
            .Select(s => new SkillInfo(s.Id, s.Name, s.KindCode, s.Alignment, s.UnlockLevel, s.MpCost,
                s.CooldownSeconds, s.Coefficient, s.RequiredSpirit, s.RequiredHonor,
                session.LearnedSkills.Contains(s.Id)))
            .ToList();

        var response = new SkillListResponse(ErrorCode.None, player.Spr, player.Honor, skills);
        Send(session, Opcode.SkillListResult, response.Encode());
        return Task.FromResult<SkillListResponse?>(response);
    }

    public async Task<SkillLearnResult?> LearnSkillAsync(GameSession session, SkillLearnRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.SkillLearn))
        {
            return null;
        }

        var player = session.Player!;
        var skill = SkillCatalog.Find(request.SkillId);
        if (skill is null)
        {
            return LearnFail(session, ErrorCode.ItemNotFound, "알 수 없는 스킬입니다", request.SkillId);
        }

        var classId = ClassCatalog.ById(player.Class).ClassId;
        if (!string.Equals(skill.ClassId, classId, StringComparison.OrdinalIgnoreCase))
        {
            return LearnFail(session, ErrorCode.RequirementNotMet, "다른 직업의 스킬입니다", skill.Id);
        }

        if (session.LearnedSkills.Contains(skill.Id))
        {
            return LearnFail(session, ErrorCode.AlreadyLearned, "이미 습득한 스킬입니다", skill.Id);
        }

        if (player.Level < skill.UnlockLevel)
        {
            return LearnFail(session, ErrorCode.RequirementNotMet,
                $"레벨 {skill.UnlockLevel} 이상 필요합니다", skill.Id);
        }

        if (player.Spr < skill.RequiredSpirit)
        {
            return LearnFail(session, ErrorCode.NotEnoughSpirit,
                $"정신 {skill.RequiredSpirit} 이상 필요합니다 (현재 {player.Spr})", skill.Id);
        }

        if (!HonorAllows(player.Honor, skill))
        {
            return LearnFail(session, ErrorCode.HonorRestricted,
                skill.Alignment == "good"
                    ? $"선 계열 스킬은 명성 {skill.RequiredHonor} 이상이 필요합니다 (현재 {player.Honor})"
                    : $"악 계열 스킬은 명성 {skill.RequiredHonor} 이하가 필요합니다 (현재 {player.Honor})",
                skill.Id);
        }

        await using var db = new GameDbContext(_dbOptions);
        if (!await db.CharacterSkills.AnyAsync(s => s.CharacterId == player.CharacterId && s.SkillId == skill.Id, ct))
        {
            db.CharacterSkills.Add(new CharacterSkill
            {
                CharacterId = player.CharacterId,
                SkillId = skill.Id,
                SkillLevel = 1,
                LearnedAtUtc = DateTime.UtcNow,
            });
            await db.SaveChangesAsync(ct);
        }

        session.LearnedSkills.Add(skill.Id);
        session.PendingEvents.Add($"{skill.Name} 습득");

        var result = new SkillLearnResult(true, ErrorCode.None, $"{skill.Name} 습득", skill.Id, 1);
        Send(session, Opcode.SkillLearnResult, result.Encode());
        return result;
    }

    private SkillLearnResult LearnFail(GameSession session, ErrorCode code, string message, string skillId)
    {
        SendError(session, code, Opcode.SkillLearn, message);
        var result = new SkillLearnResult(false, code, message, skillId, 0);
        Send(session, Opcode.SkillLearnResult, result.Encode());
        return result;
    }

    /// <summary>
    /// Honor gate. A skill with requiredHonor 0 is open to everyone; otherwise good skills need the
    /// honor at or above the value and evil skills at or below it (seed alignment rule).
    /// </summary>
    internal static bool HonorAllows(int honor, SkillDefinition skill)
    {
        if (skill.RequiredHonor == 0)
        {
            return true;
        }

        return skill.Alignment == "evil" ? honor <= skill.RequiredHonor : honor >= skill.RequiredHonor;
    }

    // ---------------------------------------------------------------- cast

    public async Task<SkillCastResult?> CastSkillAsync(GameSession session, SkillCastRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.SkillCast))
        {
            return null;
        }

        var player = session.Player!;
        var entity = session.Entity!;
        var nowMs = ServerMetrics.NowMs();

        if (session.Dead || !entity.IsAlive)
        {
            return CastFail(session, ErrorCode.Dead, "쓰러진 상태에서는 스킬을 쓸 수 없습니다", request.SkillId, player.Mp);
        }

        if (!session.Limiter.TryAcquire("skill", _options.PacketsPerSecond, _options.PacketsPerSecond, nowMs))
        {
            return CastFail(session, ErrorCode.RateLimited, ErrorCodeText.Describe(ErrorCode.RateLimited), request.SkillId, player.Mp);
        }

        var skill = SkillCatalog.Find(request.SkillId);
        if (skill is null)
        {
            return CastFail(session, ErrorCode.ItemNotFound, "알 수 없는 스킬입니다", request.SkillId, player.Mp);
        }

        if (!session.LearnedSkills.Contains(skill.Id))
        {
            return CastFail(session, ErrorCode.RequirementNotMet, "습득하지 않은 스킬입니다", skill.Id, player.Mp);
        }

        if (!HonorAllows(player.Honor, skill))
        {
            return CastFail(session, ErrorCode.HonorRestricted, "명성 조건을 만족하지 못합니다", skill.Id, player.Mp);
        }

        if (session.Cooldowns.TryGetValue(skill.Id, out var readyAt) && nowMs < readyAt)
        {
            var left = (int)(readyAt - nowMs);
            SendError(session, ErrorCode.OnCooldown, Opcode.SkillCast, $"재사용까지 {left / 1000.0:0.0}초 남았습니다");
            var cooldownResult = new SkillCastResult(false, ErrorCode.OnCooldown, "cooldown", skill.Id, 0, false, 0, player.Mp, left);
            Send(session, Opcode.SkillCastResult, cooldownResult.Encode());
            return cooldownResult;
        }

        if (player.Mp < skill.MpCost)
        {
            return CastFail(session, ErrorCode.NotEnoughMp, $"마나가 부족합니다 (필요 {skill.MpCost})", skill.Id, player.Mp);
        }

        // Resolve the target set first so a bad target costs no mana.
        Entity? primaryTarget = null;
        List<Entity> areaTargets = new();
        lock (_worldGate)
        {
            primaryTarget = request.TargetEntityId > 0 ? World.FindEntity(request.TargetEntityId) : null;

            if (skill.IsHeal)
            {
                primaryTarget ??= entity;
            }
            else if (skill.IsArea)
            {
                areaTargets = World.NearbyMonsters(request.TargetX, request.TargetY, CombatSystem.AreaRadius, 6, session.Entity?.MapId ?? 0);
                areaTargets.AddRange(World.Entities.Where(e => e.Kind == EntityKind.Player && e.Id != entity.Id
                                                              && e.IsAlive && Math.Abs(e.X - request.TargetX) + Math.Abs(e.Y - request.TargetY) <= CombatSystem.AreaRadius)
                    .Take(4));
                if (areaTargets.Count == 0)
                {
                    return CastFail(session, ErrorCode.TargetNotFound, "범위 안에 대상이 없습니다", skill.Id, player.Mp);
                }
            }
            else
            {
                if (primaryTarget is null || !primaryTarget.IsAlive)
                {
                    return CastFail(session, ErrorCode.TargetNotFound, "대상을 찾을 수 없습니다", skill.Id, player.Mp);
                }

                if (!CombatSystem.InSkillRange(entity, primaryTarget))
                {
                    return CastFail(session, ErrorCode.BadRequest, "스킬 사거리 밖입니다", skill.Id, player.Mp);
                }
            }
        }

        var magic = player.IsMagicUser || skill.Kind is "buff" or "debuff" or "heal";
        player.Mp -= skill.MpCost;
        entity.Mp = player.Mp;
        session.Cooldowns[skill.Id] = nowMs + skill.CooldownSeconds * 1000L;

        var cooldownMs = skill.CooldownSeconds * 1000;
        int totalDamage = 0;
        var hits = 0;
        var critical = false;
        var killedNames = new List<string>();

        if (skill.IsHeal)
        {
            var heal = (int)Math.Round((magic ? player.AttackMagic : player.AttackPhysical) * skill.Coefficient);
            var target = primaryTarget ?? entity;
            var maxHp = target.Id == entity.Id ? player.MaxHp : target.MaxHp;
            target.Hp = Math.Min(maxHp, target.Hp + heal);
            if (target.Id == entity.Id)
            {
                player.Hp = target.Hp;
            }

            session.PendingEvents.Add($"{skill.Name} · HP +{heal}");
            hits = 1;
        }
        else if (skill.IsBuff || skill.IsDebuff)
        {
            var profile = EffectProfiles.For(skill.Coefficient, skill.IsDebuff);
            var target = primaryTarget ?? entity;
            ApplyEffect(session, skill, profile, nowMs, target.Id != entity.Id);
            session.PendingEvents.Add($"{skill.Name} 적용");
            hits = 1;
        }
        else
        {
            var targets = skill.IsArea ? areaTargets : new List<Entity> { primaryTarget! };
            foreach (var target in targets.Where(t => t.IsAlive && t.Id != entity.Id))
            {
                int damage;
                bool crit;
                lock (_worldGate)
                {
                    damage = CombatSystem.ComputeSkillDamage(
                        magic ? player.AttackMagic : player.AttackPhysical,
                        skill.Coefficient, target.Defense, magic, _random, out crit);
                    target.Hp = Math.Max(0, target.Hp - damage);
                }

                totalDamage += damage;
                hits++;
                critical |= crit;
                Send(session, Opcode.CombatEvent, new CombatEvent(entity.Id, target.Id, damage, crit, target.Hp <= 0,
                    skill.IsArea ? CombatEvent.KindAoe : magic ? CombatEvent.KindMagic : CombatEvent.KindPhysical,
                    skill.Id, target.Hp).Encode());

                if (target.Kind == EntityKind.Player && target.SessionId is { } targetSessionId)
                {
                    var victim = Sessions.FirstOrDefault(s => s.Id == targetSessionId);
                    if (victim is not null)
                    {
                        Send(victim, Opcode.CombatEvent, new CombatEvent(entity.Id, target.Id, damage, crit,
                            target.Hp <= 0, CombatEvent.KindMagic, skill.Id, target.Hp).Encode());
                        if (target.Hp <= 0)
                        {
                            await OnPlayerKilledByPlayerAsync(session, victim, ct);
                        }
                    }
                }
                else if (target.Hp <= 0)
                {
                    killedNames.Add(target.Name);
                    await RewardMonsterKillAsync(session, target, ct);
                }
            }
        }

        if (skill.IsDebuff || skill.IsBuff)
        {
            SendEffects(session, nowMs);
        }

        await RecomputeStatsAsync(session, ct);

        var verb = skill.IsHeal ? "회복" : skill.IsBuff ? "강화" : skill.IsDebuff ? "약화" : "명중";
        var message = killedNames.Count > 0
            ? $"{skill.Name} · {totalDamage} 피해 · {killedNames[0]} 처치"
            : $"{skill.Name} · {verb} {(skill.IsHeal ? string.Empty : totalDamage.ToString() + " 피해")}".Trim();

        var result = new SkillCastResult(true, ErrorCode.None, message, skill.Id, totalDamage, critical, hits, player.Mp, cooldownMs);
        Send(session, Opcode.SkillCastResult, result.Encode());
        await SaveCharacterAsync(session, ct);
        return result;
    }

    private SkillCastResult CastFail(GameSession session, ErrorCode code, string message, string skillId, int mpLeft)
    {
        SendError(session, code, Opcode.SkillCast, message);
        var result = new SkillCastResult(false, code, message, skillId, 0, false, 0, mpLeft, 0);
        Send(session, Opcode.SkillCastResult, result.Encode());
        return result;
    }

    // ---------------------------------------------------------------- effects

    private void ApplyEffect(GameSession session, SkillDefinition skill, EffectProfile profile, long nowMs, bool onOther)
    {
        if (onOther)
        {
            // Buffs/debuffs on another player are modelled as debuffs on their session when we know it.
            return;
        }

        var id = Interlocked.Increment(ref _effectIdCounter);
        session.Effects.RemoveAll(e => string.Equals(e.SkillId, skill.Id, StringComparison.OrdinalIgnoreCase));
        session.Effects.Add(new ActiveEffect(id, skill.Name, skill.Id, skill.IsDebuff, nowMs, profile.DurationMs,
            profile.AttackDelta, profile.DefenseDelta, profile.HpPerTick, profile.MoveDelta));

        RecalculateEffectDeltas(session);
    }

    private static void RecalculateEffectDeltas(GameSession session)
    {
        session.EffectAttackDelta = session.Effects.Sum(e => e.AttackDelta);
        session.EffectDefenseDelta = session.Effects.Sum(e => e.DefenseDelta);
    }

    /// <summary>Runs once per tick: applies per-second healing/damage and drops expired effects.</summary>
    private void TickEffects(GameSession session, long nowMs, List<(GameSession Session, List<int> Expired)> expired)
    {
        if (session.Effects.Count == 0)
        {
            return;
        }

        var removed = new List<int>();
        var statsDirty = false;

        foreach (var effect in session.Effects.ToList())
        {
            if (nowMs >= effect.NextTickAtMs)
            {
                effect.NextTickAtMs = nowMs + 1000;
                if (effect.HpPerTick != 0 && session.Entity is not null)
                {
                    session.Entity.Hp = Math.Clamp(session.Entity.Hp + effect.HpPerTick, 0, session.Player!.MaxHp);
                    session.Player.Hp = session.Entity.Hp;
                    if (session.Entity.Hp == 0 && !session.Dead)
                    {
                        MarkPlayerDead(session, effect.Name, nowMs);
                    }
                }
            }

            if (effect.IsExpired(nowMs))
            {
                session.Effects.Remove(effect);
                removed.Add(effect.Id);
                statsDirty = true;
            }
        }

        if (statsDirty)
        {
            RecalculateEffectDeltas(session);
            expired.Add((session, removed));
        }
    }

    internal void SendEffects(GameSession session, long nowMs)
    {
        var effects = session.Effects
            .Select(e => new EffectInfo(e.Id, e.Name, e.IsDebuff, e.RemainingMs(nowMs), e.TicksLeft(nowMs),
                e.AttackDelta, e.DefenseDelta, e.HpPerTick, e.MoveDelta))
            .ToList();

        Send(session, Opcode.EffectsUpdate, new EffectsUpdate(effects).Encode());
    }

    public void SendBuffList(GameSession session)
    {
        if (!session.InWorld)
        {
            return;
        }

        SendEffects(session, ServerMetrics.NowMs());
    }
}
