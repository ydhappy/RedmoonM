using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using RedmoonM.Persistence;
using RedmoonM.Persistence.Entities;

namespace RedmoonM.Server.Economy;

/// <summary>멱등 처리 결과 한 건. 같은 키로 다시 오면 이 값을 그대로 돌려준다.</summary>
public sealed record EconomyReceipt(string Kind, string ResultJson, string ResultHash, DateTime CreatedAtUtc);

/// <summary>
/// 경제 명령 멱등성 원장(SV-09). 키는 (캐릭터, 요청 키)이며 24시간 보관한다.
/// 호출 흐름:
///   1) <see cref="FindAsync"/> 로 이미 처리한 키인지 본다 → 있으면 결과만 반환.
///   2) 처리 후 <see cref="StoreAsync"/> 로 결과를 남긴다(같은 트랜잭션에서 커밋).
/// 동시에 같은 키가 두 번 들어와도 유니크 인덱스가 두 번째 저장을 막고,
/// 두 번째 요청은 첫 결과를 읽어 돌려준다.
/// </summary>
public static class EconomyLedger
{
    public static readonly TimeSpan Retention = TimeSpan.FromHours(24);

    public const string KindShopBuy = "shop_buy";
    public const string KindShopSell = "shop_sell";
    public const string KindKillReward = "kill_reward";
    public const string KindDrop = "drop";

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
        object result, CancellationToken ct = default)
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

        var json = JsonSerializer.Serialize(result);
        db.EconomyIdempotency.Add(new EconomyIdempotency
        {
            CharacterId = characterId,
            RequestKey = key,
            Kind = kind,
            ResultJson = json,
            ResultHash = Hash(json),
            CreatedAtUtc = DateTime.UtcNow,
        });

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
