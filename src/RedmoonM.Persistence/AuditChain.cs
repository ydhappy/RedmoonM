using System.Security.Cryptography;
using System.Text;
using RedmoonM.Persistence.Entities;

namespace RedmoonM.Persistence;

/// <summary>
/// Append-only hash chain for audit_logs. Every row's hash covers the previous row's hash plus
/// its own fields, so a deleted or edited row breaks the chain and <see cref="Verify"/> reports it.
/// The manager console and the in-game // commands both write through <see cref="Append"/>.
/// </summary>
public static class AuditChain
{
    public const string Genesis = "";

    public static string ComputeHash(
        string prevHash,
        string operatorName,
        string action,
        string targetType,
        string targetId,
        string targetName,
        string reason,
        string detail,
        DateTime createdAtUtc,
        string ipAddress = "",
        string result = "")
    {
        var payload = string.Join('\u001f',
            prevHash,
            operatorName,
            action,
            targetType,
            targetId,
            targetName,
            reason,
            detail,
            createdAtUtc.Ticks.ToString(),
            ipAddress,
            result);

        var digest = SHA256.HashData(Encoding.UTF8.GetBytes(payload));
        return Convert.ToHexString(digest).ToLowerInvariant();
    }

    /// <summary>Hash of the newest row, or <see cref="Genesis"/> when the log is empty.</summary>
    public static string LastHash(GameDbContext db) =>
        db.AuditLogs.OrderByDescending(a => a.Id).Select(a => a.Hash).FirstOrDefault() ?? Genesis;

    /// <summary>Stamps the row's PrevHash/Hash against the current chain and adds it to the context.</summary>
    public static AuditLog Append(GameDbContext db, AuditLog log)
    {
        log.PrevHash = LastHash(db);
        log.Hash = ComputeHash(log.PrevHash, log.OperatorName, log.Action, log.TargetType,
            log.TargetId, log.TargetName, log.Reason, log.Detail, log.CreatedAtUtc, log.IpAddress, log.Result);
        db.AuditLogs.Add(log);
        return log;
    }

    public static AuditLog Append(
        GameDbContext db,
        string operatorName,
        string operatorRole,
        string action,
        string targetType,
        string targetId,
        string targetName,
        string reason,
        string detail,
        string ipAddress = "",
        string result = "ok") =>
        Append(db, new AuditLog
        {
            OperatorName = operatorName,
            OperatorRole = operatorRole,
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

    /// <summary>
    /// Walks the chain in id order. Rows written before 0.2.0 have no hash and are treated as the
    /// chain's prefix, so an upgraded database still verifies.
    /// </summary>
    public static AuditVerification Verify(IEnumerable<AuditLog> orderedById)
    {
        var previous = Genesis;
        var checkedRows = 0;
        long? brokenId = null;
        var legacy = 0;

        foreach (var row in orderedById)
        {
            if (string.IsNullOrEmpty(row.Hash))
            {
                legacy++;
                continue;
            }

            checkedRows++;
            var expected = ComputeHash(previous, row.OperatorName, row.Action, row.TargetType,
                row.TargetId, row.TargetName, row.Reason, row.Detail, row.CreatedAtUtc, row.IpAddress, row.Result);

            if (!string.Equals(row.PrevHash, previous, StringComparison.OrdinalIgnoreCase) ||
                !string.Equals(row.Hash, expected, StringComparison.OrdinalIgnoreCase))
            {
                brokenId ??= row.Id;
            }

            previous = row.Hash;
        }

        return new AuditVerification(brokenId is null, checkedRows, legacy, brokenId, previous);
    }

    public static AuditVerification Verify(GameDbContext db) =>
        Verify(db.AuditLogs.OrderBy(a => a.Id).ToList());
}

/// <summary>Result of an audit chain walk.</summary>
public sealed record AuditVerification(bool Ok, int CheckedRows, int LegacyRows, long? BrokenId, string HeadHash);
