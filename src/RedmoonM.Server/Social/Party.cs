namespace RedmoonM.Server.Social;

/// <summary>Loot rules for a party (seed design: 순차 지급 / 자유 획득).</summary>
public static class LootRules
{
    public const string Sequential = "순차";
    public const string Free = "자유";

    public static bool IsValid(string? rule) => rule is Sequential or Free;

    public static string Normalize(string? rule) => IsValid(rule) ? rule! : Sequential;
}

/// <summary>
/// A party. Membership is by character id; the world entity is looked up when a packet is built.
/// Parties live in memory only: a server restart disbands them (documented in docs/02 §4.6).
/// </summary>
public sealed class Party
{
    public const int MaxMembers = 6;

    public Party(int id, long leaderCharacterId)
    {
        Id = id;
        LeaderCharacterId = leaderCharacterId;
        Members.Add(leaderCharacterId);
    }

    public int Id { get; }

    public long LeaderCharacterId { get; private set; }

    public List<long> Members { get; } = new();

    public string LootRule { get; private set; } = LootRules.Sequential;

    /// <summary>Experience is shared with members within this many tiles (design value).</summary>
    public int ShareRadius { get; private set; } = 12;

    /// <summary>Rotation cursor for sequential loot.</summary>
    public int LootCursor { get; set; }

    public DateTimeOffset CreatedAt { get; } = DateTimeOffset.UtcNow;

    public bool IsFull => Members.Count >= MaxMembers;

    public bool Contains(long characterId) => Members.Contains(characterId);

    public bool Add(long characterId)
    {
        if (IsFull || Contains(characterId))
        {
            return false;
        }

        Members.Add(characterId);
        return true;
    }

    public bool Remove(long characterId)
    {
        if (!Members.Remove(characterId))
        {
            return false;
        }

        if (LeaderCharacterId == characterId)
        {
            LeaderCharacterId = Members.FirstOrDefault();
        }

        return true;
    }

    public void SetSettings(string? lootRule, int shareRadius)
    {
        LootRule = LootRules.Normalize(lootRule);
        ShareRadius = Math.Clamp(shareRadius <= 0 ? ShareRadius : shareRadius, 1, 40);
    }

    /// <summary>Next member in the rotation, used when the rule is 순차.</summary>
    public long NextSequentialRecipient()
    {
        if (Members.Count == 0)
        {
            return LeaderCharacterId;
        }

        var index = LootCursor % Members.Count;
        LootCursor = (LootCursor + 1) % Members.Count;
        return Members[index];
    }
}

/// <summary>An outstanding party invitation, valid for <see cref="LifetimeSeconds"/>.</summary>
public sealed class PartyInvitation
{
    public const int LifetimeSeconds = 30;

    public PartyInvitation(int partyId, long fromCharacterId, long toCharacterId)
    {
        PartyId = partyId;
        FromCharacterId = fromCharacterId;
        ToCharacterId = toCharacterId;
        ExpiresAt = DateTimeOffset.UtcNow.AddSeconds(LifetimeSeconds);
    }

    public int PartyId { get; }
    public long FromCharacterId { get; }
    public long ToCharacterId { get; }
    public DateTimeOffset ExpiresAt { get; }

    public bool IsExpired => DateTimeOffset.UtcNow > ExpiresAt;
}
