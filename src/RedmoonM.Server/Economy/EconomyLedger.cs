using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using RedmoonM.Persistence;
using RedmoonM.Persistence.Entities;

namespace RedmoonM.Server.Economy;

/// <summary>멱등 처리 결과 한 건. 같은 키로 다시 오면 이 값을 그대로 돌려준다.</summary>
public sealed record EconomyReceipt(string Kind, string ResultJson, string ResultHash, DateTime CreatedAtUtc);

/// <summary>원장 집계 한 줄: 흐름 구분·명령 종류별 건수와 골드 합계(2026-12-09 추가).</summary>
public sealed record EconomySummaryRow(string Direction, string Kind, int Count, long GoldDelta, DateTime LastAtUtc);

/// <summary>
/// 경제 명령 멱등성 원장(SV-09). 키는 (캐릭터, 요청 키)이며 24시간 보관한다.
/// 호출 흐름:
///   1) <see cref="FindAsync"/> 로 이미 처리한 키인지 본다 → 있으면 결과만 반환.
///   2) 처리 후 <see cref="StoreAsync"/> 로 결과를 남긴다(같은 트랜잭션에서 커밋).
/// 동시에 같은 키가 두 번 들어와도 유니크 인덱스가 두 번째 저장을 막고,
/// 두 번째 요청은 첫 결과를 읽어 돌려준다.
/// </summary>
/// <remarks>
/// 2026-12-09 보완: 원장 행에 <c>Direction</c>(지급 · 차감 · 보상)과 <c>GoldDelta</c>를 남기고,
/// <see cref="SummaryAsync"/> 로 그 합계를 한 번에 집계한다. 상점 구매·판매 경로는 잔액 변경과
/// 원장 기록을 같은 <c>SaveChanges</c>(=한 트랜잭션)로 커밋한다(<see cref="GameCore"/> 의 CommitEconomyAsync).
/// </remarks>
public static class EconomyLedger
{
    public static readonly TimeSpan Retention = TimeSpan.FromHours(24);

    public const string KindShopBuy = "shop_buy";
    public const string KindShopSell = "shop_sell";
    public const string KindKillReward = "kill_reward";
    public const string KindDrop = "drop";

    /// <summary>지급 — 재화가 캐릭터에서 나간다(구매).</summary>
    public const string DirectionDebit = "debit";

    /// <summary>차감 — 재화가 캐릭터로 들어온다(판매).</summary>
    public const string DirectionCredit = "credit";

    /// <summary>보상 — 사냥·퀘스트로 들어온다.</summary>
    public const string DirectionReward = "reward";

    /// <summary>명령 종류 → 흐름 구분. 모르는 종류는 지급(나가는 쪽)으로 본다.</summary>
    public static string DirectionFor(string kind) => kind switch
    {
        KindShopSell => DirectionCredit,
        KindKillReward or KindDrop => DirectionReward,
        _ => DirectionDebit,
    };

    public static string Hash(string payload) =>
        Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(payload)))[..32].ToLowerInvariant();

    public static async Task<EconomyReceipt?> FindAsync(GameDbContext db, long characterId, string key, CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(key))
        {
            return null;
        }

        var row = await db.EconomyIdempotency
            .AsNoTracking()
            .FirstOrDefaultAsync(e => e.CharacterId == characterId && e.RequestKey == key, ct);
        if (row is null)
        {
            return null;
        }

        // 만료된 키는 "처리된 적 없음"으로 본다(행은 기동 시 정리).
        return DateTime.UtcNow - row.CreatedAtUtc > Retention
            ? null
            : new EconomyReceipt(row.Kind, row.ResultJson, row.ResultHash, row.CreatedAtUtc);
    }

    /// <summary>결과를 저장한다. 같은 키가 이미 있으면 아무 것도 하지 않고 false.</summary>
    public static async Task<bool> StoreAsync(GameDbContext db, long characterId, string key, string kind,
        object result, CancellationToken ct = default) =>
        await StoreAsync(db, characterId, key, kind, DirectionFor(kind), 0, result, ct);

    /// <summary>결과를 흐름 구분·골드 증감과 함께 저장한다. 같은 키가 이미 있으면 아무 것도 하지 않고 false.</summary>
    public static async Task<bool> StoreAsync(GameDbContext db, long characterId, string key, string kind,
        string direction, long goldDelta, object result, CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(key))
        {
            return false;
        }

        var exists = await db.EconomyIdempotency
            .AnyAsync(e => e.CharacterId == characterId && e.RequestKey == key, ct);
        if (exists)
        {
            return false;
        }

        db.EconomyIdempotency.Add(CreateRow(characterId, key, kind, direction, goldDelta, result));

        try
        {
            await db.SaveChangesAsync(ct);
            return true;
        }
        catch (DbUpdateException)
        {
            // 동시에 같은 키가 저장된 경우: 첫 결과가 정본이므로 이 요청의 저장은 버린다.
            db.ChangeTracker.Clear();
            return false;
        }
    }

    /// <summary>원장 행을 만든다(호출자가 같은 SaveChanges 에 묶어 커밋할 때 쓴다).</summary>
    public static EconomyIdempotency CreateRow(long characterId, string key, string kind, string direction,
        long goldDelta, object result)
    {
        var json = JsonSerializer.Serialize(result);
        return new EconomyIdempotency
        {
            CharacterId = characterId,
            RequestKey = key,
            Kind = kind,
            Direction = string.IsNullOrWhiteSpace(direction) ? DirectionFor(kind) : direction,
            GoldDelta = goldDelta,
            ResultJson = json,
            ResultHash = Hash(json),
            CreatedAtUtc = DateTime.UtcNow,
        };
    }

    /// <summary>보관 기간이 지난 키를 정리한다(기동 시 1회).</summary>
    public static async Task<int> PruneAsync(GameDbContext db, CancellationToken ct = default)
    {
        var cutoff = DateTime.UtcNow - Retention;
        var expired = await db.EconomyIdempotency.Where(e => e.CreatedAtUtc < cutoff).ToListAsync(ct);
        if (expired.Count == 0)
        {
            return 0;
        }

        db.EconomyIdempotency.RemoveRange(expired);
        await db.SaveChangesAsync(ct);
        return expired.Count;
    }

    /// <summary>
    /// 흐름 구분·명령 종류별 집계(건수·골드 합계·마지막 시각). 원장 종류 구분 필드의 소비처다.
    /// </summary>
    public static async Task<IReadOnlyList<EconomySummaryRow>> SummaryAsync(GameDbContext db, long characterId,
        DateTime sinceUtc, CancellationToken ct = default)
    {
        var rows = await db.EconomyIdempotency
            .AsNoTracking()
            .Where(e => e.CharacterId == characterId && e.CreatedAtUtc >= sinceUtc)
            .GroupBy(e => new { e.Direction, e.Kind })
            .Select(g => new EconomySummaryRow(
                g.Key.Direction,
                g.Key.Kind,
                g.Count(),
                g.Sum(e => e.GoldDelta),
                g.Max(e => e.CreatedAtUtc)))
            .ToListAsync(ct);

        return rows
            .OrderBy(r => r.Direction, StringComparer.Ordinal)
            .ThenBy(r => r.Kind, StringComparer.Ordinal)
            .ToList();
    }

    public static T? Deserialize<T>(EconomyReceipt receipt) where T : class
    {
        try
        {
            return JsonSerializer.Deserialize<T>(receipt.ResultJson);
        }
        catch (JsonException)
        {
            return null;
        }
    }
}
