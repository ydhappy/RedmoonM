namespace RedmoonM.Server.Economy;

/// <summary>One stack put into the trade window.</summary>
public sealed record TradeStack(long EntryId, string ItemCode, string Name, int Quantity, int EnhanceLevel);

/// <summary>
/// A 1:1 trade. Both sides must offer, then both must confirm; changing an offer clears both
/// confirmations. Nothing moves in the database until <see cref="GameCore"/> completes the trade.
/// </summary>
public sealed class TradeSession
{
    public TradeSession(int id, long aCharacterId, int aEntityId, long bCharacterId, int bEntityId)
    {
        Id = id;
        ACharacterId = aCharacterId;
        AEntityId = aEntityId;
        BCharacterId = bCharacterId;
        BEntityId = bEntityId;
    }

    public int Id { get; }
    public long ACharacterId { get; }
    public int AEntityId { get; }
    public long BCharacterId { get; }
    public int BEntityId { get; }

    public long AGold { get; private set; }
    public long BGold { get; private set; }
    public List<TradeStack> AItems { get; } = new();
    public List<TradeStack> BItems { get; } = new();
    public bool AConfirmed { get; private set; }
    public bool BConfirmed { get; private set; }
    public DateTimeOffset OpenedAt { get; } = DateTimeOffset.UtcNow;
    public bool Completed { get; private set; }

    public bool Involves(long characterId) => characterId == ACharacterId || characterId == BCharacterId;

    public long Other(long characterId) => characterId == ACharacterId ? BCharacterId : ACharacterId;

    public int OtherEntity(long characterId) => characterId == ACharacterId ? BEntityId : AEntityId;

    public void SetOffer(long characterId, long gold, IEnumerable<TradeStack> items)
    {
        if (characterId == ACharacterId)
        {
            AGold = gold;
            AItems.Clear();
            AItems.AddRange(items);
        }
        else
        {
            BGold = gold;
            BItems.Clear();
            BItems.AddRange(items);
        }

        // Any change voids both confirmations: the other side must see the final offer.
        AConfirmed = false;
        BConfirmed = false;
    }

    public void Confirm(long characterId, bool confirm)
    {
        if (characterId == ACharacterId)
        {
            AConfirmed = confirm;
        }
        else
        {
            BConfirmed = confirm;
        }
    }

    public bool BothConfirmed => AConfirmed && BConfirmed;

    public void MarkCompleted() => Completed = true;

    public void Cancel()
    {
        AConfirmed = false;
        BConfirmed = false;
        AItems.Clear();
        BItems.Clear();
        AGold = 0;
        BGold = 0;
    }
}

/// <summary>An outstanding trade request.</summary>
public sealed class TradeInvite
{
    public const int LifetimeSeconds = 30;

    public TradeInvite(long fromCharacterId, long toCharacterId)
    {
        FromCharacterId = fromCharacterId;
        ToCharacterId = toCharacterId;
        ExpiresAt = DateTimeOffset.UtcNow.AddSeconds(LifetimeSeconds);
    }

    public long FromCharacterId { get; }
    public long ToCharacterId { get; }
    public DateTimeOffset ExpiresAt { get; }

    public bool IsExpired => DateTimeOffset.UtcNow > ExpiresAt;
}

/// <summary>NPC shop definitions (own design; prices come from seed/items.json).</summary>
public sealed record ShopDefinition(int Id, string Title, string NpcName, string Greeting);

public static class ShopCatalog
{
    public static readonly IReadOnlyList<ShopDefinition> All = new List<ShopDefinition>
    {
        new(1, "달빛 평원 잡화점", "상인 미르", "필요한 것을 골라 보게."),
        new(2, "대장간", "대장장이 로한", "강화는 여기서. 실패하면 책임 못 지네."),
    };

    public static ShopDefinition? Find(int id) => All.FirstOrDefault(s => s.Id == id);
}

/// <summary>Design values for the daily attendance reward.</summary>
public static class AttendanceRules
{
    public const long BaseGold = 300;
    public const long PerDayGold = 100;
    public const int MaxStreak = 7;
    public const int RationQuantity = 3;

    public static long GoldFor(int streak) => BaseGold + Math.Min(streak, MaxStreak) * PerDayGold;
}
