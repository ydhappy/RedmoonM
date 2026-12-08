using RedmoonM.Server.World;

namespace RedmoonM.Server;

/// <summary>Character values the session owns while the player is in the world.</summary>
public sealed class PlayerState
{
    public long CharacterId { get; init; }
    public string Name { get; init; } = string.Empty;
    public byte Class { get; init; }
    public int Level { get; set; } = 1;
    public int Exp { get; set; }
    public int Hp { get; set; }
    public int MaxHp { get; set; }
    public int Mp { get; set; }
    public int MaxMp { get; set; }
    public long Gold { get; set; }
    public int MapId { get; set; } = 1;
    public int Channel { get; set; }
    public int X { get; set; }
    public int Y { get; set; }
}

/// <summary>One authenticated client connection and its world state.</summary>
public sealed class GameSession
{
    public Guid Id { get; } = Guid.NewGuid();

    /// <summary>Reconnect token handed to the client at login.</summary>
    public string Token { get; } = Guid.NewGuid().ToString("N");

    public long AccountId { get; init; }
    public string AccountName { get; init; } = string.Empty;

    public ISessionTransport Transport { get; set; } = null!;

    public DateTimeOffset ConnectedAt { get; } = DateTimeOffset.UtcNow;
    public DateTimeOffset LastSeen { get; set; } = DateTimeOffset.UtcNow;

    public PlayerState? Player { get; set; }
    public Entity? Entity { get; set; }

    public RateLimiter Limiter { get; } = new();
    public List<string> PendingEvents { get; } = new();

    public bool InWorld => Entity is not null && Player is not null;

    public bool IsClosed { get; private set; }

    public void Close() => IsClosed = true;

    /// <summary>Rebinds a dropped session to a new connection using its reconnect token.</summary>
    public void Reattach(ISessionTransport transport)
    {
        Transport = transport;
        LastSeen = DateTimeOffset.UtcNow;
        IsClosed = false;
    }
}
