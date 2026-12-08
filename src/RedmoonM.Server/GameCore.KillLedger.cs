using RedmoonM.Persistence;
using RedmoonM.Server.Economy;

namespace RedmoonM.Server;

/// <summary>몬스터 처치 보상(경험치·골드·드롭)의 멱등 결과.</summary>
public sealed record KillRewardReceipt(int Exp, int Gold, string? DropItemCode);

/// <summary>
/// 처치 보상 멱등성(SV-09). 같은 몬스터 처치가 두 번 처리되면(중복 패킷·재시도) 보상을 두 번 주지 않고
/// 첫 결과를 그대로 돌려준다. 키는 캐릭터·엔티티·초 단위 시각이라 재시작 후 엔티티 id 재사용과도 겹치지 않는다.
/// </summary>
public sealed partial class GameCore
{
    internal static string KillRewardKey(long characterId, int entityId, long nowMs) =>
        $"kill:{characterId}:{entityId}:{nowMs / 1000}";

    internal async Task<KillRewardReceipt?> FindKillReceiptAsync(long characterId, string key, CancellationToken ct)
    {
        await using var db = new GameDbContext(_dbOptions);
        var receipt = await EconomyLedger.FindAsync(db, characterId, key, ct);
        return receipt is null ? null : EconomyLedger.Deserialize<KillRewardReceipt>(receipt);
    }

    internal async Task StoreKillReceiptAsync(long characterId, string key, KillRewardReceipt value, CancellationToken ct)
    {
        await using var db = new GameDbContext(_dbOptions);
        await EconomyLedger.StoreAsync(db, characterId, key, EconomyLedger.KindKillReward,
            EconomyLedger.DirectionReward, value.Gold, value, ct);
    }
}
