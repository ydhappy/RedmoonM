using Microsoft.EntityFrameworkCore;
using RedmoonM.Persistence;
using RedmoonM.Persistence.Entities;
using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using RedmoonM.Server.Economy;

namespace RedmoonM.Server;

/// <summary>Quest definitions (own content; monster names come from the seed).</summary>
public sealed record QuestDefinition(
    int Id,
    string Title,
    string Description,
    string TargetMonster,
    int Required,
    int MinLevel,
    int RewardExp,
    long RewardGold,
    string RewardItemCode,
    int RewardItemQuantity);

public static class QuestCatalog
{
    /// <summary>
    /// 퀘스트 대상은 seed monsters.json 의 몬스터 이름을 그대로 쓴다(콘텐츠 수치는 seed 기준).
    /// 35·45번은 확장 계보 해금용 전직 시험 퀘스트다.
    /// </summary>
    public static readonly IReadOnlyList<QuestDefinition> All = new List<QuestDefinition>
    {
        new(1, "골목의 깡패", "새벽 마당 골목을 어지럽히는 깡패를 정리해 주세요.", "깡패", 5, 1, 200, 500, "field_ration", 3),
        new(2, "불량배 소탕", "담장 골목의 불량배를 쫓아내 주세요.", "불량배", 8, 3, 600, 1200, "field_ration", 5),
        new(3, "첩자 색출", "등불 거리에 숨어든 첩자를 찾아내세요.", "첩자", 3, 5, 1500, 3000, "spirit_stone", 1),
        new(35, "전직 시험 · 균형", "균형형 계보의 시험: 사이보그 30마리를 처리하세요.", "사이보그", 30, 30, 50000, 40000, "tide_shard", 2),
        new(45, "전직 시험 · 무기", "다무기 계보의 시험: 정찰기 30마리를 처리하세요.", "정찰기", 30, 40, 120000, 90000, "tide_shard", 3),
    };

    public static QuestDefinition? Find(int id) => All.FirstOrDefault(q => q.Id == id);
}

/// <summary>Quests, daily attendance and rankings.</summary>
public sealed partial class GameCore
{
    private const byte QuestStateRewarded = 3;

    // ---------------------------------------------------------------- quests

    public async Task<QuestListResponse?> QuestListAsync(GameSession session, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.QuestList))
        {
            return null;
        }

        await using var db = new GameDbContext(_dbOptions);
        var characterId = session.Player!.CharacterId;
        var rows = await db.QuestProgress.Where(q => q.CharacterId == characterId).ToListAsync(ct);
        var level = session.Player.Level;

        var quests = new List<QuestInfo>();
        foreach (var definition in QuestCatalog.All)
        {
            var row = rows.FirstOrDefault(r => r.QuestId == definition.Id);
            if (row is null)
            {
                if (level < definition.MinLevel)
                {
                    continue;
                }

                quests.Add(new QuestInfo(definition.Id, definition.Title, definition.Description,
                    definition.TargetMonster, definition.Required, 0, QuestStates.Available,
                    definition.RewardExp, definition.RewardGold, definition.MinLevel));
                continue;
            }

            var state = row.State == QuestStateRewarded ? QuestStates.Complete : row.State;
            quests.Add(new QuestInfo(definition.Id, definition.Title, definition.Description,
                definition.TargetMonster, definition.Required, row.Progress, state,
                definition.RewardExp, definition.RewardGold, definition.MinLevel));
        }

        var response = new QuestListResponse(ErrorCode.None, quests);
        Send(session, Opcode.QuestListResult, response.Encode());
        return response;
    }

    public async Task<QuestResult?> QuestAcceptAsync(GameSession session, QuestIdRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.QuestAccept))
        {
            return null;
        }

        var definition = QuestCatalog.Find(request.QuestId);
        if (definition is null)
        {
            return QuestFail(session, ErrorCode.QuestNotFound, "퀘스트를 찾을 수 없습니다", request.QuestId, 0);
        }

        if (session.Player!.Level < definition.MinLevel)
        {
            return QuestFail(session, ErrorCode.RequirementNotMet,
                $"레벨 {definition.MinLevel} 이상 필요합니다", definition.Id, 0);
        }

        await using var db = new GameDbContext(_dbOptions);
        var characterId = session.Player.CharacterId;
        var existing = await db.QuestProgress.FirstOrDefaultAsync(
            q => q.CharacterId == characterId && q.QuestId == definition.Id, ct);

        if (existing is not null && existing.State != QuestStateRewarded)
        {
            return QuestFail(session, ErrorCode.QuestAlreadyActive, "이미 진행 중인 퀘스트입니다", definition.Id, existing.Progress);
        }

        if (existing is not null && existing.State == QuestStateRewarded)
        {
            db.QuestProgress.Remove(existing);
        }

        db.QuestProgress.Add(new QuestProgress
        {
            CharacterId = characterId,
            QuestId = definition.Id,
            Progress = 0,
            State = QuestStates.Active,
            UpdatedAtUtc = DateTime.UtcNow,
        });
        await db.SaveChangesAsync(ct);

        session.PendingEvents.Add($"퀘스트 수락: {definition.Title}");
        var result = new QuestResult(true, ErrorCode.None, $"{definition.Title} 수락", definition.Id, 0, 0, 0);
        Send(session, Opcode.QuestResult, result.Encode());
        return result;
    }

    public async Task<QuestResult?> QuestCompleteAsync(GameSession session, QuestIdRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.QuestComplete))
        {
            return null;
        }

        var definition = QuestCatalog.Find(request.QuestId);
        if (definition is null)
        {
            return QuestFail(session, ErrorCode.QuestNotFound, "퀘스트를 찾을 수 없습니다", request.QuestId, 0);
        }

        await using var db = new GameDbContext(_dbOptions);
        var characterId = session.Player!.CharacterId;
        var row = await db.QuestProgress.FirstOrDefaultAsync(
            q => q.CharacterId == characterId && q.QuestId == definition.Id, ct);

        if (row is null || row.State == QuestStateRewarded)
        {
            return QuestFail(session, ErrorCode.QuestNotActive, "진행 중인 퀘스트가 아닙니다", definition.Id, 0);
        }

        if (row.Progress < definition.Required)
        {
            return QuestFail(session, ErrorCode.QuestNotComplete,
                $"목표 {definition.Required} 중 {row.Progress} 달성", definition.Id, row.Progress);
        }

        session.Player.Exp += definition.RewardExp;
        session.Player.Gold += definition.RewardGold;
        ApplyLevelUps(session.Player);

        if (!string.IsNullOrEmpty(definition.RewardItemCode))
        {
            await AddItemAsync(db, characterId, definition.RewardItemCode, definition.RewardItemQuantity, ct);
        }

        row.State = QuestStateRewarded;
        row.UpdatedAtUtc = DateTime.UtcNow;
        await db.SaveChangesAsync(ct);

        var result = new QuestResult(true, ErrorCode.None,
            $"{definition.Title} 완료 · +{definition.RewardExp} EXP · +{definition.RewardGold} 골드",
            definition.Id, row.Progress, definition.RewardExp, definition.RewardGold);
        Send(session, Opcode.QuestResult, result.Encode());
        await SendInventoryUpdate(session, db, $"{definition.Title} 보상", ct);
        await SaveCharacterAsync(session, ct);
        return result;
    }

    /// <summary>Kill hook: advances every active quest that targets this monster.</summary>
    internal async Task AdvanceQuestsAsync(long characterId, string monsterName, CancellationToken ct)
    {
        await using var db = new GameDbContext(_dbOptions);
        var rows = await db.QuestProgress
            .Where(q => q.CharacterId == characterId && q.State == QuestStates.Active)
            .ToListAsync(ct);
        if (rows.Count == 0)
        {
            return;
        }

        var changed = false;
        foreach (var row in rows)
        {
            var definition = QuestCatalog.Find(row.QuestId);
            if (definition is null || !string.Equals(definition.TargetMonster, monsterName, StringComparison.Ordinal))
            {
                continue;
            }

            row.Progress = Math.Min(definition.Required, row.Progress + 1);
            row.UpdatedAtUtc = DateTime.UtcNow;
            if (row.Progress >= definition.Required)
            {
                row.State = QuestStates.Complete;
            }

            changed = true;
        }

        if (changed)
        {
            await db.SaveChangesAsync(ct);
        }
    }

    private QuestResult QuestFail(GameSession session, ErrorCode code, string message, int questId, int progress)
    {
        SendError(session, code, Opcode.QuestAccept, message);
        var result = new QuestResult(false, code, message, questId, progress, 0, 0);
        Send(session, Opcode.QuestResult, result.Encode());
        return result;
    }

    // ---------------------------------------------------------------- attendance

    public async Task<AttendanceResult?> AttendanceClaimAsync(GameSession session, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.AttendanceClaim))
        {
            return null;
        }

        var today = DateTime.Now.Date;
        var day = today.ToString("yyyy-MM-dd");
        var yesterday = today.AddDays(-1).ToString("yyyy-MM-dd");

        await using var db = new GameDbContext(_dbOptions);
        var characterId = session.Player!.CharacterId;
        if (await db.Attendance.AnyAsync(a => a.CharacterId == characterId && a.Day == day, ct))
        {
            SendError(session, ErrorCode.AttendanceAlreadyClaimed, Opcode.AttendanceClaim);
            var already = new AttendanceResult(false, ErrorCode.AttendanceAlreadyClaimed,
                "오늘 출석은 이미 받았습니다", 0, 0, 0);
            Send(session, Opcode.AttendanceResult, already.Encode());
            return already;
        }

        var previous = await db.Attendance.FirstOrDefaultAsync(
            a => a.CharacterId == characterId && a.Day == yesterday, ct);
        var streak = previous is null ? 1 : Math.Min(AttendanceRules.MaxStreak, previous.Streak + 1);
        var gold = AttendanceRules.GoldFor(streak);

        session.Player.Gold += gold;
        db.Attendance.Add(new Attendance
        {
            CharacterId = characterId,
            Day = day,
            Streak = streak,
            Gold = gold,
            ClaimedAtUtc = DateTime.UtcNow,
        });

        var (ok, _, _, _) = await AddItemAsync(db, characterId, "field_ration", AttendanceRules.RationQuantity, ct);
        await db.SaveChangesAsync(ct);

        var result = new AttendanceResult(true, ErrorCode.None,
            $"{streak}일 연속 출석 · +{gold} 골드" + (ok ? $" · 비상 식량 {AttendanceRules.RationQuantity}" : string.Empty),
            streak, gold, ok ? AttendanceRules.RationQuantity : 0);
        Send(session, Opcode.AttendanceResult, result.Encode());
        await SendInventoryUpdate(session, db, "출석 보상", ct);
        return result;
    }

    // ---------------------------------------------------------------- rankings

    public async Task<RankingListResponse?> RankingAsync(GameSession session, RankingRequest request, CancellationToken ct = default)
    {
        await using var db = new GameDbContext(_dbOptions);
        var kind = request.Kind;
        var query = db.Characters.Where(c => c.DeletedAtUtc == null);

        var rows = kind switch
        {
            RankingKinds.Gold => await query.OrderByDescending(c => c.Gold).ThenByDescending(c => c.Level).Take(20).ToListAsync(ct),
            RankingKinds.Honor => await query.OrderByDescending(c => c.Honor).ThenByDescending(c => c.Level).Take(20).ToListAsync(ct),
            RankingKinds.Pvp => await query.OrderByDescending(c => c.PvpKills).ThenByDescending(c => c.Level).Take(20).ToListAsync(ct),
            _ => await query.OrderByDescending(c => c.Level).ThenByDescending(c => c.Exp).Take(20).ToListAsync(ct),
        };

        var entries = rows.Select((c, index) => new RankingEntry(index + 1, c.Name, c.Level, c.Exp, c.Gold, c.Honor, c.Guild)).ToList();
        var response = new RankingListResponse(kind, entries);
        Send(session, Opcode.RankingList, response.Encode());
        return response;
    }
}
