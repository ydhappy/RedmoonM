using System.Collections.Concurrent;
using System.Security.Cryptography;

namespace RedmoonM.Server.Auth;

/// <summary>Short-lived token proving "this account authenticated recently" on the login server.</summary>
public sealed record AuthToken(string Value, long AccountId, string AccountName, DateTimeOffset ExpiresAt)
{
    public bool IsExpired => DateTimeOffset.UtcNow >= ExpiresAt;
}

/// <summary>One-time ticket the client presents to the game server instead of a password.</summary>
public sealed record LoginTicket(string Value, long AccountId, string AccountName, DateTimeOffset ExpiresAt)
{
    public bool IsExpired => DateTimeOffset.UtcNow >= ExpiresAt;

    public int RemainingSeconds => (int)Math.Max(0, (ExpiresAt - DateTimeOffset.UtcNow).TotalSeconds);
}

/// <summary>
/// In-memory store for auth tokens and game tickets. Tickets are single-use: redeeming removes them,
/// so a leaked ticket cannot open a second session. A restart invalidates everything (the client
/// simply logs in again), which is the intended trade-off for not writing secrets to disk.
/// </summary>
public sealed class LoginTicketStore
{
    private readonly ConcurrentDictionary<string, AuthToken> _authTokens = new(StringComparer.Ordinal);
    private readonly ConcurrentDictionary<string, LoginTicket> _tickets = new(StringComparer.Ordinal);
    private readonly TimeSpan _authLifetime;
    private readonly TimeSpan _ticketLifetime;

    public LoginTicketStore(TimeSpan? authLifetime = null, TimeSpan? ticketLifetime = null)
    {
        _authLifetime = authLifetime ?? TimeSpan.FromSeconds(60);
        _ticketLifetime = ticketLifetime ?? TimeSpan.FromSeconds(45);
    }

    public AuthToken IssueAuthToken(long accountId, string accountName)
    {
        Prune();
        var token = new AuthToken(NewSecret(), accountId, accountName, DateTimeOffset.UtcNow.Add(_authLifetime));
        _authTokens[token.Value] = token;
        return token;
    }

    /// <summary>Consumes an auth token; returns null when it is unknown or expired.</summary>
    public AuthToken? RedeemAuthToken(string? value)
    {
        if (string.IsNullOrWhiteSpace(value) || !_authTokens.TryRemove(value, out var token))
        {
            return null;
        }

        return token.IsExpired ? null : token;
    }

    public LoginTicket IssueTicket(long accountId, string accountName)
    {
        Prune();
        var ticket = new LoginTicket(NewSecret(), accountId, accountName, DateTimeOffset.UtcNow.Add(_ticketLifetime));
        _tickets[ticket.Value] = ticket;
        return ticket;
    }

    /// <summary>Consumes a ticket; returns null when it is unknown, used or expired.</summary>
    public LoginTicket? RedeemTicket(string? value)
    {
        if (string.IsNullOrWhiteSpace(value) || !_tickets.TryRemove(value, out var ticket))
        {
            return null;
        }

        return ticket.IsExpired ? null : ticket;
    }

    /// <summary>Peaks at a ticket without consuming it (used by tests and diagnostics).</summary>
    public LoginTicket? Find(string? value) =>
        value is not null && _tickets.TryGetValue(value, out var ticket) ? ticket : null;

    public int TicketCount => _tickets.Count;

    public int AuthTokenCount => _authTokens.Count;

    /// <summary>Drops expired entries. Called on every issue and by the host tick.</summary>
    public int Prune()
    {
        var removed = 0;
        foreach (var (key, token) in _authTokens)
        {
            if (token.IsExpired && _authTokens.TryRemove(key, out _))
            {
                removed++;
            }
        }

        foreach (var (key, ticket) in _tickets)
        {
            if (ticket.IsExpired && _tickets.TryRemove(key, out _))
            {
                removed++;
            }
        }

        return removed;
    }

    private static string NewSecret() => Convert.ToHexString(RandomNumberGenerator.GetBytes(24)).ToLowerInvariant();
}
