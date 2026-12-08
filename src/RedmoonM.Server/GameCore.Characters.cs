using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Logging;
using RedmoonM.Persistence;
using RedmoonM.Persistence.Entities;
using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using RedmoonM.Server.Catalogs;
using RedmoonM.Server.Stats;
using RedmoonM.Server.Mvp;

namespace RedmoonM.Server;

/// <summary>Character lifecycle: deletion with a grace period, restore, stat allocation.</summary>
public sealed partial class GameCore
{
    /// <summary>Marks a character for deletion. The row survives until the grace period ends.</summary>
    public async Task<CharacterOpResult> DeleteCharacterAsync(GameSession session, DeleteCharacterRequest request, CancellationToken ct = default)
    {
        await using var db = new GameDbContext(_dbOptions);
        var character = await db.Characters.FirstOrDefaultAsync(c => c.Id == request.CharacterId, ct);
        if (character is null || character.AccountId != session.AccountId)
        {
            Metrics.Error();
            return new CharacterOpResult(false, ErrorCode.CharacterNotFound, ErrorCodeText.Describe(ErrorCode.CharacterNotFound));
        }

        if (character.DeletedAtUtc is not null)
        {
            return new CharacterOpResult(true, ErrorCode.None,
                $"이미 삭제 대기 중입니다 (복구 가능 기간 {_options.CharacterDeletionGraceDays}일)");
        }

        if (session.InWorld && session.Player?.CharacterId == character.Id)
        {
            return new CharacterOpResult(false, ErrorCode.BadRequest, "월드에 접속 중인 캐릭터는 삭제할 수 없습니다");
        }

        if (await db.Characters.CountAsync(c => c.AccountId == session.AccountId && c.DeletedAtUtc == null, ct) <= 1)
        {
            return new CharacterOpResult(false, ErrorCode.BadRequest, "마지막 캐릭터는 삭제할 수 없습니다");
        }

        character.DeletedAtUtc = DateTime.UtcNow;
        await db.SaveChangesAsync(ct);
        _logger?.LogInformation("character marked deleted account={Account} name={Name}", session.AccountName, character.Name);

        return new CharacterOpResult(true, ErrorCode.None,
            $"{character.Name} 삭제 예약 · {_options.CharacterDeletionGraceDays}일 안에 복구할 수 있습니다");
    }

    /// <summary>Cancels a pending deletion.</summary>
    public async Task<CharacterOpResult> RestoreCharacterAsync(GameSession session, RestoreCharacterRequest request, CancellationToken ct = default)
    {
        await using var db = new GameDbContext(_dbOptions);
        var character = await db.Characters.FirstOrDefaultAsync(c => c.Id == request.CharacterId, ct);
        if (character is null || character.AccountId != session.AccountId)
        {
            Metrics.Error();
            return new CharacterOpResult(false, ErrorCode.CharacterNotFound, ErrorCodeText.Describe(ErrorCode.CharacterNotFound));
        }

        if (character.DeletedAtUtc is null)
        {
            return new CharacterOpResult(true, ErrorCode.None, "삭제 대기 상태가 아닙니다");
        }

        character.DeletedAtUtc = null;
        await db.SaveChangesAsync(ct);
        return new CharacterOpResult(true, ErrorCode.None, $"{character.Name} 캐릭터를 복구했습니다");
    }

    /// <summary>Characters whose grace period ran out are removed for good (rows cascade).</summary>
    public async Task<int> PurgeExpiredCharactersAsync(CancellationToken ct = default)
    {
        var cutoff = DateTime.UtcNow.AddDays(-_options.CharacterDeletionGraceDays);
        await using var db = new GameDbContext(_dbOptions);
        var expired = await db.Characters.Where(c => c.DeletedAtUtc != null && c.DeletedAtUtc < cutoff).ToListAsync(ct);
        if (expired.Count == 0)
        {
            return 0;
        }

        db.Characters.RemoveRange(expired);
        await db.SaveChangesAsync(ct);
        _logger?.LogInformation("purged {Count} expired characters", expired.Count);
        return expired.Count;
    }

    /// <summary>Spends bonus points on one primary stat.</summary>
    public async Task<StatUpdate?> AllocateStatAsync(GameSession session, AllocateStatRequest request, CancellationToken ct = default)
    {
        if (!session.InWorld || session.Player is null)
        {
            SendError(session, ErrorCode.NotInWorld, Opcode.AllocateStat);
            return null;
        }

        var player = session.Player;
        var points = Math.Clamp(request.Points <= 0 ? 1 : request.Points, 1, 50);
        if (points > player.StatPoints)
        {
            SendError(session, ErrorCode.NotEnoughStatPoints, Opcode.AllocateStat);
            return null;
        }

        switch (request.Stat)
        {
            case StatKeys.Str:
                player.Str += points;
                break;
            case StatKeys.Spr:
                player.Spr += points;
                break;
            case StatKeys.Dex:
                player.Dex += points;
                break;
            case StatKeys.Pow:
                player.Pow += points;
                break;
            default:
                SendError(session, ErrorCode.BadRequest, Opcode.AllocateStat, "알 수 없는 능력치입니다");
                return null;
        }

        player.StatPoints -= points;
        await RecomputeStatsAsync(session, ct);

        var update = BuildStatUpdate(session);
        Send(session, Opcode.StatUpdate, update.Encode());
        await SaveCharacterAsync(session, ct);
        return update;
    }

    /// <summary>Derived stats packet for the session's current state.</summary>
    internal StatUpdate BuildStatUpdate(GameSession session)
    {
        var player = session.Player!;
        return new StatUpdate(player.Str, player.Spr, player.Dex, player.Pow, player.StatPoints, player.Honor,
            player.AttackPhysical, player.AttackMagic, player.Defense, player.Accuracy, player.Evasion,
            session.Entity?.Hp ?? player.Hp, player.MaxHp, player.Mp, player.MaxMp);
    }

    /// <summary>
    /// Recomputes attack/defense/accuracy/evasion from stats, worn equipment and active effects and
    /// pushes the new values onto the entity so combat and monster AI see them immediately.
    /// </summary>
    internal async Task RecomputeStatsAsync(GameSession session, CancellationToken ct = default)
    {
        await using var db = new GameDbContext(_dbOptions);
        await RecomputeStatsAsync(db, session, session.Player!, ct);
    }

    internal Task RecomputeStatsAsync(GameDbContext db, GameSession session, PlayerState player, CancellationToken ct) =>
        RecomputeStatsCoreAsync(db, session, player, ct);

    private async Task RecomputeStatsCoreAsync(GameDbContext db, GameSession session, PlayerState player, CancellationToken ct)
    {
        var equipped = await db.Inventory
            .Where(i => i.CharacterId == player.CharacterId && i.EquipSlot != string.Empty)
            .Join(db.Items, i => i.ItemId, item => item.Id, (i, item) => new { i, item })
            .ToListAsync(ct);

        var gear = equipped.Select(e =>
        {
            var definition = ItemCatalog.Find(e.item.Code);
            var baseAttack = definition?.Attack ?? e.item.Attack;
            var baseDefense = definition?.Defense ?? e.item.Defense;
            return (Attack: EnhancedValue(baseAttack, e.i.EnhanceLevel), Defense: EnhancedValue(baseDefense, e.i.EnhanceLevel));
        });

        var derived = StatFormulas.Compute(player.Str, player.Spr, player.Dex, player.Pow, player.Level, gear,
            session.EffectAttackDelta, session.EffectDefenseDelta);

        player.AttackPhysical = derived.AttackPhysical;
        player.AttackMagic = derived.AttackMagic;
        player.Defense = derived.Defense;
        player.Accuracy = derived.Accuracy;
        player.Evasion = derived.Evasion;

        // MVP 프로필: docs/13 §7 의 atk/matk/def 를 직업 base·growth 로 계산한다.
        var mvpClass = MvpProfile.Catalog?.Class(player.Class);
        if (mvpClass is not null)
        {
            var mvpGear = equipped.Select(e => MvpProfile.Catalog!.ItemByCode(e.item.Code))
                .Where(item => item is not null)
                .Select(item => (Attack: item!.Attack, Magic: item.MagicAttack, Defense: item.Defense, Agility: item.Agility))
                .ToList();

            var agilityBonus = mvpGear.Sum(g => g.Agility);
            var mvp = MvpCatalog.Derive(mvpClass, player.Level,
                gearAttack: mvpGear.Sum(g => g.Attack),
                gearMagic: mvpGear.Sum(g => g.Magic),
                gearDefense: mvpGear.Sum(g => g.Defense));

            player.AttackPhysical = mvp.Attack;
            player.AttackMagic = mvp.MagicAttack;
            player.Defense = mvp.Defense;
            player.Accuracy = mvp.Accuracy;
            player.Evasion = mvp.Evasion;
            player.MaxHp = mvp.MaxHp;
            player.MaxMp = mvp.MaxMp;
            player.GrowthHp = mvpClass.GrowthHp;
            player.GrowthMp = mvpClass.GrowthMp;
            player.Hp = Math.Clamp(player.Hp, 1, player.MaxHp);
            player.Mp = Math.Clamp(player.Mp, 0, player.MaxMp);
            player.CriticalChance = MvpFormulas.CriticalChance(player.Dex + agilityBonus);
            player.AttacksPerSecond = MvpFormulas.AttackSpeed(mvpClass.AtkSpeed);
        }

        if (session.Entity is not null)
        {
            session.Entity.Attack = player.AttackPhysical;
            session.Entity.Defense = player.Defense;
            session.Entity.Accuracy = player.Accuracy;
            session.Entity.Evasion = player.Evasion;
        }
    }

    /// <summary>Each +1 adds 5% of the base value rounded up, plus 1 (design value).</summary>
    public static int EnhancedValue(int baseValue, int enhanceLevel) =>
        baseValue + (int)Math.Ceiling(baseValue * 0.05 * enhanceLevel) + enhanceLevel;

    /// <summary>Applies the level-up rule and grants the bonus points (seed: +3 per level).</summary>
    internal int ApplyLevelUps(PlayerState player)
    {
        var before = player.Level;
        Progression.ApplyLevelUps(player);
        var gained = player.Level - before;
        if (gained > 0)
        {
            player.StatPoints += gained * StatFormulas.PointsPerLevel;
        }

        return gained;
    }
}
