using Microsoft.EntityFrameworkCore;
using RedmoonM.Persistence;
using RedmoonM.Persistence.Entities;

namespace RedmoonM.Manager;

public sealed record OperationResult(bool Ok, string Message, object? Data = null);

/// <summary>
/// Data-changing manager operations (ban, grant, backup ...). The HTTP layer only authenticates and
/// forwards here, so the rules and the audit trail can be unit tested without a web server.
/// </summary>
public sealed class ManagerOperations
{
    private readonly DbContextOptions<GameDbContext> _dbOptions;
    private readonly ManagerPaths _paths;

    public ManagerOperations(DbContextOptions<GameDbContext> dbOptions, ManagerPaths paths)
    {
        _dbOptions = dbOptions;
        _paths = paths;
    }

    public ManagerPaths Paths => _paths;

    public async Task<OperationResult> BanAsync(AdminPrincipal principal, long accountId, string reason, int minutes = 0, string ipAddress = "", CancellationToken ct = default)
    {
        if (reason.Trim().Length < 2)
        {
            return new OperationResult(false, "차단 사유를 2자 이상 입력하세요");
        }

        await using var db = new GameDbContext(_dbOptions);
        var account = await db.Accounts.FirstOrDefaultAsync(a => a.Id == accountId, ct);
        if (account is null)
        {
            return new OperationResult(false, "계정을 찾을 수 없습니다");
        }

        account.IsBanned = true;
        account.BanReason = reason.Trim();
        account.BanUntilUtc = minutes <= 0 ? null : DateTime.UtcNow.AddMinutes(minutes);
        var detail = minutes <= 0 ? "계정 차단(영구)" : $"계정 차단({minutes}분)";
        AddAudit(db, principal, "ban", "account", account.Id.ToString(), account.Username, reason.Trim(), detail, ipAddress);
        await db.SaveChangesAsync(ct);
        return new OperationResult(true, $"{account.Username} 차단 완료", new { account = account.Username, accountId });
    }

    public async Task<OperationResult> UnbanAsync(AdminPrincipal principal, long accountId, string reason, string ipAddress = "", CancellationToken ct = default)
    {
        await using var db = new GameDbContext(_dbOptions);
        var account = await db.Accounts.FirstOrDefaultAsync(a => a.Id == accountId, ct);
        if (account is null)
        {
            return new OperationResult(false, "계정을 찾을 수 없습니다");
        }

        account.IsBanned = false;
        account.BanReason = string.Empty;
        account.BanUntilUtc = null;
        AddAudit(db, principal, "unban", "account", account.Id.ToString(), account.Username,
            string.IsNullOrWhiteSpace(reason) ? "해제" : reason.Trim(), "계정 차단 해제", ipAddress);
        await db.SaveChangesAsync(ct);
        return new OperationResult(true, $"{account.Username} 차단 해제", new { account = account.Username, accountId });
    }

    /// <summary>Grants gold and/or an item stack, and always writes an audit_logs row.</summary>
    public async Task<OperationResult> GrantAsync(
        AdminPrincipal principal,
        string characterName,
        string? itemCode,
        int quantity,
        long gold,
        string reason,
        string ipAddress = "",
        CancellationToken ct = default)
    {
        var name = (characterName ?? string.Empty).Trim();
        var why = (reason ?? string.Empty).Trim();

        if (name.Length == 0)
        {
            return new OperationResult(false, "캐릭터 이름이 필요합니다");
        }

        if (why.Length < 2)
        {
            return new OperationResult(false, "지급 사유를 2자 이상 입력하세요");
        }

        if (gold < 0 || gold > 1_000_000_000)
        {
            return new OperationResult(false, "골드 값이 허용 범위를 벗어났습니다");
        }

        if (gold == 0 && string.IsNullOrWhiteSpace(itemCode))
        {
            return new OperationResult(false, "지급할 아이템 또는 골드를 지정하세요");
        }

        await using var db = new GameDbContext(_dbOptions);
        var character = await db.Characters.FirstOrDefaultAsync(c => c.Name == name, ct);
        if (character is null)
        {
            return new OperationResult(false, "캐릭터를 찾을 수 없습니다");
        }

        var details = new List<string>();
        var count = Math.Clamp(quantity <= 0 ? 1 : quantity, 1, 999);

        if (gold > 0)
        {
            character.Gold += gold;
            details.Add($"골드 +{gold}");
        }

        if (!string.IsNullOrWhiteSpace(itemCode))
        {
            var code = itemCode.Trim();
            var item = await db.Items.FirstOrDefaultAsync(i => i.Code == code, ct);
            if (item is null)
            {
                return new OperationResult(false, $"아이템 코드 '{code}'를 찾을 수 없습니다");
            }

            var stack = await db.Inventory.FirstOrDefaultAsync(i => i.CharacterId == character.Id && i.ItemId == item.Id, ct);
            if (stack is null)
            {
                db.Inventory.Add(new InventoryEntry
                {
                    CharacterId = character.Id,
                    ItemId = item.Id,
                    Quantity = count,
                    AcquiredAtUtc = DateTime.UtcNow,
                });
            }
            else
            {
                stack.Quantity += count;
            }

            details.Add($"{item.Name} x{count}");
        }

        AddAudit(db, principal, "grant", "character", character.Id.ToString(), character.Name, why, string.Join(", ", details), ipAddress);
        await db.SaveChangesAsync(ct);

        return new OperationResult(true, $"{character.Name} 지급 완료", new
        {
            character = character.Name,
            characterId = character.Id,
            gold = character.Gold,
            granted = details,
        });
    }

    /// <summary>Creates a consistent snapshot with VACUUM INTO and records it in the audit log.</summary>
    public async Task<OperationResult> BackupAsync(AdminPrincipal principal, CancellationToken ct = default)
    {
        var fileName = $"redmoon-{DateTime.UtcNow:yyyyMMdd-HHmmss}.db";
        var target = Path.Combine(_paths.BackupDirectory, fileName);
        Directory.CreateDirectory(_paths.BackupDirectory);

        // SQLite does not allow a bound parameter in VACUUM INTO, so the file name is inlined.
        // It is generated here (timestamp + fixed prefix) and single quotes are doubled.
        var escaped = target.Replace("'", "''");
        await using var db = new GameDbContext(_dbOptions);
#pragma warning disable EF1002
        await db.Database.ExecuteSqlRawAsync($"VACUUM INTO '{escaped}'", ct);
#pragma warning restore EF1002

        var info = new FileInfo(target);
        var size = info.Exists ? info.Length : 0;

        await using var auditDb = new GameDbContext(_dbOptions);
        AddAudit(auditDb, principal, "backup", "database", "0", Path.GetFileName(_paths.DatabasePath), "-", fileName);
        await auditDb.SaveChangesAsync(ct);

        return new OperationResult(true, $"백업 생성: {fileName}", new { file = fileName, sizeBytes = size });
    }

    public List<BackupFile> ListBackups()
    {
        if (!Directory.Exists(_paths.BackupDirectory))
        {
            return new List<BackupFile>();
        }

        return new DirectoryInfo(_paths.BackupDirectory)
            .GetFiles("*.db")
            .OrderByDescending(f => f.LastWriteTimeUtc)
            .Select(f => new BackupFile(f.Name, f.Length, f.LastWriteTimeUtc))
            .ToList();
    }

    /// <summary>Writes one row into the append-only hash chain shared with the in-game commands.</summary>
    public static void AddAudit(GameDbContext db, AdminPrincipal principal, string action, string targetType,
        string targetId, string targetName, string reason, string detail, string ipAddress = "", string result = "ok")
    {
        AuditChain.Append(db, new AuditLog
        {
            OperatorName = principal.Name,
            OperatorRole = principal.Role,
            Action = action,
            TargetType = targetType,
            TargetId = targetId,
            TargetName = targetName,
            Reason = reason,
            Detail = detail,
            IpAddress = ipAddress,
            Result = result,
            CreatedAtUtc = DateTime.UtcNow,
        });
    }
}

public sealed record BackupFile(string Name, long SizeBytes, DateTime ModifiedUtc);

/// <summary>Where the manager keeps the database and the backup folder.</summary>
public sealed record ManagerPaths(string DatabasePath, string BackupDirectory);

/// <summary>Role policy for the manager API: who may call what.</summary>
public static class AdminPolicy
{
    public const int Ok = 200;
    public const int Unauthorized = 401;
    public const int Forbidden = 403;

    /// <summary>Returns 200, 401 or 403 for the given principal and requirement.</summary>
    public static int Check(AdminPrincipal? principal, bool adminOnly)
    {
        if (principal is null)
        {
            return Unauthorized;
        }

        if (adminOnly && !principal.IsAdmin)
        {
            return Forbidden;
        }

        return Ok;
    }
}
