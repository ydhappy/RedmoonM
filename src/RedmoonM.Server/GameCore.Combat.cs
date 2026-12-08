using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Logging;
using RedmoonM.Persistence;
using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using RedmoonM.Server.Catalogs;
using RedmoonM.Server.Combat;
using RedmoonM.Server.World;
using RedmoonM.Server.Mvp;

namespace RedmoonM.Server;

/// <summary>Basic attack, monster rewards, PvP, death and respawn.</summary>
public sealed partial class GameCore
{
    public async Task<CombatOutcome?> AttackAsync(GameSession session, AttackRequest request, CancellationToken ct = default)
    {
        if (!session.InWorld || session.Entity is null || session.Player is null)
        {
            SendError(session, ErrorCode.NotInWorld, Opcode.Attack);
            return null;
        }

        if (session.Dead || !session.Entity.IsAlive)
        {
            SendError(session, ErrorCode.Dead, Opcode.Attack);
            return null;
        }

        if (!session.Limiter.TryAcquire("attack", _options.PacketsPerSecond, _options.PacketsPerSecond, ServerMetrics.NowMs()))
        {
            SendError(session, ErrorCode.RateLimited, Opcode.Attack);
            return null;
        }

        CombatOutcome outcome;
        Entity? target;
        bool targetIsPlayer;
        var nowMs = ServerMetrics.NowMs();

        lock (_worldGate)
        {
            var attacker = session.Entity;
            target = World.FindEntity(request.TargetEntityId);
            if (target is null || !target.IsAlive)
            {
                SendError(session, ErrorCode.TargetNotFound, Opcode.Attack);
                return null;
            }

            if (target.Kind == EntityKind.Npc)
            {
                SendError(session, ErrorCode.BadRequest, Opcode.Attack, "NPC 는 공격할 수 없습니다");
                return null;
            }

            if (target.Id == attacker.Id)
            {
                SendError(session, ErrorCode.BadRequest, Opcode.Attack, "자신을 공격할 수 없습니다");
                return null;
            }

            if (!CombatSystem.InRange(attacker, target))
            {
                SendError(session, ErrorCode.BadRequest, Opcode.Attack, "공격 사거리 밖입니다");
                return null;
            }

            targetIsPlayer = target.Kind == EntityKind.Player;
            if (targetIsPlayer && (IsSafeZone(target) || IsSafeZone(attacker)))
            {
                SendError(session, ErrorCode.BadRequest, Opcode.Attack, "안전 지역에서는 다른 모험가를 공격할 수 없습니다");
                return null;
            }

            // MVP: 공격 속도(baseAtkSpeed × 1.2)보다 빨리 연타할 수 없다.
            if (MvpProfile.Active && MvpProfile.Catalog?.Class(session.Player.Class) is { } attackClass)
            {
                var interval = MvpFormulas.AttackIntervalMs(attackClass.AtkSpeed);
                var last = session.LastAttackAtMs;
                if (interval > 0 && last > 0 && nowMs - last < interval)
                {
                    SendError(session, ErrorCode.OnCooldown, Opcode.Attack,
                        MvpErrorCodes.Format(ErrorCode.OnCooldown, $"공격 속도보다 빠릅니다 ({interval}ms)"));
                    return null;
                }

                session.LastAttackAtMs = nowMs;
            }

            // Accuracy/evasion only decides PvP swings; monsters are always hit (0.1.0 behaviour).
            if (targetIsPlayer && !CombatSystem.RollHit(session.Player.Accuracy, target.Evasion, _random))
            {
                outcome = new CombatOutcome(0, false, false, 0, 0, null);
                Send(session, Opcode.CombatEvent, new CombatEvent(attacker.Id, target.Id, 0, false, false,
                    CombatEvent.KindPhysical, string.Empty, target.Hp).Encode());
                return outcome;
            }

            outcome = MvpProfile.Active
                ? MvpBasicAttack(attacker, target, session)
                : CombatSystem.ApplyAttack(attacker, target, _random);
            var damageKind = session.Player.IsMagicUser ? CombatEvent.KindMagic : CombatEvent.KindPhysical;
            Send(session, Opcode.CombatEvent, new CombatEvent(attacker.Id, target.Id, outcome.Damage, outcome.Critical,
                outcome.Killed, damageKind, string.Empty, target.Hp).Encode());
        }

        if (targetIsPlayer)
        {
            var victim = FindSessionByEntity(target.Id);
            if (victim is not null)
            {
                Send(victim, Opcode.CombatEvent, new CombatEvent(session.Entity.Id, target.Id, outcome.Damage,
                    outcome.Critical, outcome.Killed, CombatEvent.KindPhysical, string.Empty, target.Hp).Encode());
            }

            if (outcome.Killed && victim is not null)
            {
                await OnPlayerKilledByPlayerAsync(session, victim, ct);
            }

            return outcome;
        }

        if (outcome.Killed)
        {
            var reward = await RewardMonsterKillAsync(session, target!, ct);
            outcome = outcome with
            {
                ExpGained = reward.Exp,
                GoldGained = reward.Gold,
                DropItemCode = reward.DropItemCode,
            };
        }

        return outcome;
    }

    /// <summary>MVP 기본 공격(power 100): 물리/마법 공식 + 치명타 min(0.35, agi/400) ×1.5.</summary>
    private CombatOutcome MvpBasicAttack(Entity attacker, Entity target, GameSession session)
    {
        var player = session.Player!;
        var magic = player.IsMagicUser;
        var critical = _random.NextDouble() < player.CriticalChance;
        var damage = MvpFormulas.SkillDamage(magic, magic ? player.AttackMagic : player.AttackPhysical, 100,
            target.Defense, target.MagicDefense, MvpFormulas.DamageRoll(_random.NextDouble()), critical);

        target.Hp = Math.Max(0, target.Hp - damage);
        return new CombatOutcome(damage, critical, target.Hp <= 0, 0, 0, null);
    }

    private GameSession? FindSessionByEntity(int entityId) =>
        _byAccount.Values.FirstOrDefault(s => s.InWorld && s.Entity?.Id == entityId);

    /// <summary>
    /// B5: 사냥 보상(경험치·골드·레벨)을 DB에서 원자적으로 적용한다. 읽은 값(Level·Exp·Gold)을 WHERE 에
    /// 넣은 낙관적 동시성으로 다시 시도하므로, 동시에 두 마리를 처치해도 한쪽 보상이 사라지지 않는다.
    /// 캐릭터 단위 경제 게이트로 주기 저장과도 직렬화한다. 반환값은 이번에 오른 레벨 수.
    /// </summary>
    internal async Task<int> AwardProgressAsync(GameSession session, int exp, long gold, CancellationToken ct)
    {
        var player = session.Player;
        if (player is null || (exp <= 0 && gold == 0))
        {
            return 0;
        }

        var gate = EconomyGate(player.CharacterId);
        await gate.WaitAsync(ct);
        try
        {
            await using var db = new GameDbContext(_dbOptions);
            for (var attempt = 0; attempt < 5; attempt++)
            {
                var row = await db.Characters.AsNoTracking().FirstOrDefaultAsync(c => c.Id == player.CharacterId, ct);
                if (row is null)
                {
                    return 0;
                }

                var (level, levelExp, levels) = Progression.AddExp(row.Level, row.Exp, exp);
                var newGold = row.Gold + gold;

                var affected = await db.Database.ExecuteSqlInterpolatedAsync($@"
UPDATE ""characters""
   SET ""Level"" = {level}, ""Exp"" = {levelExp}, ""Gold"" = {newGold}
 WHERE ""Id"" = {player.CharacterId} AND ""Level"" = {row.Level} AND ""Exp"" = {row.Exp} AND ""Gold"" = {row.Gold}", ct);
                if (affected == 1)
                {
                    return ApplyAwardToSession(session, level, levelExp, newGold, levels);
                }

                // 다른 경로(다른 처치·상점)가 행을 먼저 바꿨다 → 최신 값으로 다시 계산한다.
                await Task.Delay(2, ct);
            }

            // 다섯 번 모두 경합에 졌다: 보상을 잃지 않도록 세션에만 반영하고 다음 저장에 맡긴다.
            _logger?.LogWarning("award retry exhausted character={Character} exp={Exp} gold={Gold}",
                player.Name, exp, gold);
            player.Exp += exp;
            player.Gold += gold;
            var gained = Progression.ApplyLevelUps(player);
            session.LastPersistedGold = player.Gold;
            return gained;
        }
        finally
        {
            gate.Release();
        }
    }

    /// <summary>DB에 커밋된 보상 값을 세션 상태에 반영한다.</summary>
    private static int ApplyAwardToSession(GameSession session, int level, int exp, long gold, int levels)
    {
        var player = session.Player!;
        player.Level = level;
        player.Exp = exp;
        player.Gold = gold;

        for (var i = 0; i < levels; i++)
        {
            player.MaxHp += Math.Max(1, player.GrowthHp);
            player.MaxMp += Math.Max(0, player.GrowthMp);
        }

        if (levels > 0)
        {
            player.Hp = player.MaxHp;
        }

        if (session.Entity is not null)
        {
            session.Entity.Hp = player.Hp;
            session.Entity.MaxHp = player.MaxHp;
            session.Entity.Level = player.Level;
        }

        session.LastPersistedGold = gold;
        return levels;
    }

    /// <summary>Experience, gold, loot, quest progress and party sharing for one monster kill.</summary>
    internal async Task<(int Exp, int Gold, string? DropItemCode)> RewardMonsterKillAsync(GameSession killer, Entity monster, CancellationToken ct)
    {
        if (MvpProfile.Active)
        {
            return await RewardMonsterKillMvpAsync(killer, monster, ct);
        }

        var rewardNowMs = ServerMetrics.NowMs();
        var legacyRewardKey = KillRewardKey(killer.Player!.CharacterId, monster.Id, rewardNowMs);
        if (await FindKillReceiptAsync(killer.Player.CharacterId, legacyRewardKey, ct) is { } legacyPrevious)
        {
            return (legacyPrevious.Exp, legacyPrevious.Gold, legacyPrevious.DropItemCode);
        }

        lock (_worldGate)
        {
            World.KillMonster(monster, ServerMetrics.NowMs());
        }

        var template = _templates.FirstOrDefault(t => t.TemplateId == monster.TemplateId);
        var extraGold = _random.Next(0, 5);
        var baseExp = 5 + monster.Level * 8;
        var exp = baseExp + (template?.ExpReward ?? 0);
        var gold = (template?.GoldReward ?? 0) + extraGold;
        var dropCode = template is not null && _random.NextDouble() < template.DropChance ? template.DropItemCode : null;

        var recipients = ResolveExpRecipients(killer, monster, exp);
        foreach (var (session, share) in recipients)
        {
            var levels = await AwardProgressAsync(session, share, session.Player!.CharacterId == killer.Player!.CharacterId ? gold : 0, ct);
            if (levels > 0)
            {
                session.PendingEvents.Add($"레벨 업! Lv {session.Player.Level}");
            }
        }

        var goldOwner = killer;
        var lootOwner = ResolveLootRecipient(killer, monster);

        goldOwner.PendingEvents.Add(
            $"{monster.Name} 처치 · +{exp} EXP · +{gold} 골드" + (recipients.Count > 1 ? $" (파티 {recipients.Count}명 분배)" : string.Empty));

        if (dropCode is not null)
        {
            await using var db = new GameDbContext(_dbOptions);
            var (ok, _, _, _) = await AddItemAsync(db, lootOwner.Player!.CharacterId, dropCode, 1, ct);
            if (ok)
            {
                await db.SaveChangesAsync(ct);
                lootOwner.PendingEvents.Add($"전리품: {ItemCatalog.Find(dropCode)?.Name ?? dropCode}");
            }
            else
            {
                goldOwner.PendingEvents.Add("소지품이 가득 차 전리품을 놓쳤습니다");
            }
        }

        await AdvanceQuestsAsync(killer.Player!.CharacterId, monster.Name, ct);
        // 보상(경험치·골드·레벨)은 AwardProgressAsync 가 이미 원자적으로 커밋했다. 여기서 전체 행을
        // 다시 쓰면 다른 처치가 방금 더한 보상을 덮어쓸 수 있으므로 쓰지 않는다(위치·HP 는 주기 저장).

        // Town notice for a boss kill (server-wide announcement, design value).
        if (template?.IsBoss == true)
        {
            BroadcastSystemMessage($"{killer.Player.Name} 님이 {monster.Name} 을(를) 처치했습니다");
        }

        await StoreKillReceiptAsync(killer.Player!.CharacterId, legacyRewardKey,
            new KillRewardReceipt(exp, gold, dropCode), ct);
        return (exp, gold, dropCode);
    }

    /// <summary>
    /// Experience distribution: a party shares the reward with members standing near the kill
    /// (ledger rule: distance based, remainder to the killer).
    /// </summary>
    private List<(GameSession Session, int Exp)> ResolveExpRecipients(GameSession killer, Entity monster, int exp)
    {
        var party = killer.Party;
        if (party is null || party.Members.Count <= 1)
        {
            return new List<(GameSession, int)> { (killer, exp) };
        }

        var n = Math.Max(1, exp);
        var members = new List<GameSession>();

        lock (_worldGate)
        {
            foreach (var characterId in party.Members)
            {
                var session = FindSessionByCharacter(characterId);
                if (session?.Player is null || session.Entity is null || !session.Entity.IsAlive)
                {
                    continue;
                }

                var distance = Math.Abs(session.Entity.X - monster.X) + Math.Abs(session.Entity.Y - monster.Y);
                if (distance <= party.ShareRadius)
                {
                    members.Add(session);
                }
            }
        }

        if (members.Count == 0)
        {
            return new List<(GameSession, int)> { (killer, exp) };
        }

        var share = Math.Max(1, n / members.Count);
        var result = members.Select(m => (m, share)).ToList();
        var remainder = n - share * members.Count;
        if (remainder > 0)
        {
            result[0] = (result[0].m, result[0].share + remainder);
        }

        return result;
    }

    private GameSession ResolveLootRecipient(GameSession killer, Entity monster)
    {
        var party = killer.Party;
        if (party is null || party.Members.Count <= 1 || party.LootRule != Social.LootRules.Sequential)
        {
            return killer;
        }

        var next = party.NextSequentialRecipient();
        var session = FindSessionByCharacter(next);
        return session is { InWorld: true } ? session : killer;
    }

    // ---------------------------------------------------------------- PvP / death

    private bool IsSafeZone(Entity entity) =>
        Math.Abs(entity.X - World.Map.Width / 2) + Math.Abs(entity.Y - World.Map.Height / 2) <= _options.SafeZoneRadius;

    /// <summary>
    /// Player vs player kill. Killing an innocent (honor ≥ 0) makes the attacker evil, killing an
    /// evil player restores honor (seed honor structure, penalty values are this server's design).
    /// </summary>
    private async Task OnPlayerKilledByPlayerAsync(GameSession attacker, GameSession victim, CancellationToken ct)
    {
        if (attacker.Player is null || victim.Player is null)
        {
            return;
        }

        attacker.Player.PvpKills++;
        victim.Player.PvpDeaths++;

        var honorChange = 0;
        if (victim.Player.Honor >= 0)
        {
            attacker.Player.Honor -= _options.PkHonorPenalty;
            honorChange = -_options.PkHonorPenalty;
        }
        else
        {
            attacker.Player.Honor += _options.PkHonorReward;
            honorChange = _options.PkHonorReward;
        }

        Send(attacker, Opcode.ChatDelivered, new ChatDelivered(ChatScopes.System, "시스템", string.Empty,
            $"{victim.Player.Name} 처치 · 명성 {honorChange:+#;-#;0}", ServerMetrics.NowMs()).Encode());

        lock (_worldGate)
        {
            if (victim.Entity is not null)
            {
                World.KillPlayer(victim.Entity);
            }
        }

        MarkPlayerDead(victim, attacker.Player.Name, ServerMetrics.NowMs());
        await SaveCharacterAsync(attacker, ct);
        await SaveCharacterAsync(victim, ct);
    }

    /// <summary>Applies the death penalty and puts the player into the dead state.</summary>
    internal void MarkPlayerDead(GameSession session, string killerName, long nowMs)
    {
        if (session.Player is null)
        {
            return;
        }

        var penalty = CombatSystem.DeathPenalty(session.Player.Exp);
        session.Player.Exp = Math.Max(0, session.Player.Exp - penalty);
        session.Dead = true;
        session.RespawnAtMs = nowMs + _options.AutoRespawnSeconds * 1000L;
        session.Effects.Clear();
        RecalculateEffectDeltas(session);

        var notice = new DeathNotice(killerName, "쓰러졌습니다. 잠시 후 부활합니다", penalty,
            _options.AutoRespawnSeconds, 0);
        Send(session, Opcode.DeathNotice, notice.Encode());
        session.PendingEvents.Add($"{killerName} 에게 쓰러짐 · 경험치 -{penalty}");
        _logger?.LogInformation("player died account={Account} character={Character} killer={Killer} penalty={Penalty}",
            session.AccountName, session.Player.Name, killerName, penalty);
    }

    /// <summary>Brings the player back at half health near the map centre.</summary>
    public async Task<bool> RespawnAsync(GameSession session, CancellationToken ct = default)
    {
        if (!session.InWorld || session.Player is null || session.Entity is null)
        {
            SendError(session, ErrorCode.NotInWorld, Opcode.Respawn);
            return false;
        }

        var entity = session.Entity;
        lock (_worldGate)
        {
            var centreX = World.Map.Width / 2;
            var centreY = World.Map.Height / 2;
            var x = World.ClampX(centreX + _random.Next(-3, 4));
            var y = World.ClampY(centreY + _random.Next(-3, 4));
            World.RespawnPlayer(entity, x, y, Math.Max(1, session.Player.MaxHp / 2));
        }

        session.Dead = false;
        session.RespawnAtMs = 0;
        session.Player.Hp = entity.Hp;
        session.Player.X = entity.X;
        session.Player.Y = entity.Y;

        Send(session, Opcode.StatUpdate, BuildStatUpdate(session).Encode());
        SendEffects(session, ServerMetrics.NowMs());
        session.PendingEvents.Add("부활했습니다");
        await SaveCharacterAsync(session, ct);
        return true;
    }

    private void AutoRespawnDeadPlayers(long nowMs)
    {
        foreach (var session in _byAccount.Values)
        {
            if (!session.InWorld || !session.Dead || session.RespawnAtMs == 0 || nowMs < session.RespawnAtMs)
            {
                continue;
            }

            _ = RespawnAsync(session);
        }
    }

    /// <summary>Delivers a monster's hit to the player's session.</summary>
    private void ApplyWorldEvent(WorldEvent evt, long nowMs)
    {
        var victim = FindSessionByEntity(evt.TargetEntityId);
        if (victim?.Player is null || victim.Entity is null)
        {
            return;
        }

        victim.Player.Hp = victim.Entity.Hp;
        var kind = evt.Kind == WorldEventKind.BossAoe ? CombatEvent.KindBoss : CombatEvent.KindPhysical;
        Send(victim, Opcode.CombatEvent, new CombatEvent(evt.SourceEntityId, evt.TargetEntityId, evt.Damage,
            evt.Critical, evt.Killed, kind, string.Empty, victim.Entity.Hp).Encode());

        if (evt.Killed && !victim.Dead)
        {
            MarkPlayerDead(victim, evt.SourceName, nowMs);
            _ = SaveCharacterAsync(victim);
        }
    }
}
