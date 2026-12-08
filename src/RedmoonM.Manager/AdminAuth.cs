using System.Collections.Concurrent;
using System.Security.Cryptography;

namespace RedmoonM.Manager;

public sealed record AdminPrincipal(string Name, string Role, string Token, DateTimeOffset ExpiresAt)
{
    public bool IsAdmin => string.Equals(Role, "admin", StringComparison.OrdinalIgnoreCase);
}

/// <summary>In-memory bearer tokens issued to operator logins.</summary>
public sealed class AdminTokenStore
{
    private readonly ConcurrentDictionary<string, AdminPrincipal> _tokens = new(StringComparer.Ordinal);
    private readonly TimeSpan _lifetime;

    public AdminTokenStore(TimeSpan? lifetime = null) => _lifetime = lifetime ?? TimeSpan.FromHours(8);

    public AdminPrincipal Issue(string name, string role)
    {
        var token = Convert.ToHexString(RandomNumberGenerator.GetBytes(24)).ToLowerInvariant();
        var principal = new AdminPrincipal(name, role, token, DateTimeOffset.UtcNow.Add(_lifetime));
        _tokens[token] = principal;
        return principal;
    }

    public AdminPrincipal? Resolve(string? token)
    {
        if (string.IsNullOrWhiteSpace(token) || !_tokens.TryGetValue(token, out var principal))
        {
            return null;
        }

        if (principal.ExpiresAt <= DateTimeOffset.UtcNow)
        {
            _tokens.TryRemove(token, out _);
            return null;
        }

        return principal;
    }

    public void Revoke(string token) => _tokens.TryRemove(token, out _);
}
