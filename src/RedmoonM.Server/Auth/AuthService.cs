using Microsoft.EntityFrameworkCore;
using RedmoonM.Persistence;
using RedmoonM.Persistence.Entities;
using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;

namespace RedmoonM.Server.Auth;

/// <summary>
/// The login server's account work: credential check, ban check, auth token, then a one-time game
/// ticket. The game server never sees an account password when this path is used — only tickets.
/// </summary>
public sealed class AuthService
{
    private readonly DbContextOptions<GameDbContext> _dbOptions;
    private readonly ServerOptions _options;
    private readonly LoginTicketStore _tickets;

    public AuthService(DbContextOptions<GameDbContext> dbOptions, ServerOptions options, LoginTicketStore tickets)
    {
        _dbOptions = dbOptions;
        _options = options;
        _tickets = tickets;
    }

    /// <summary>Called with (accountId, reason) when an already logged-in account authenticates again.</summary>
    public Action<long, string>? OnDuplicateLogin { get; set; }

    /// <summary>Server phase gate: when this returns false the login server refuses new authentications.</summary>
    public Func<bool>? LoginAllowed { get; set; }

    public LoginTicketStore Tickets => _tickets;

    public async Task<AuthLoginResult> LoginAsync(AuthLoginRequest request, CancellationToken ct = default)
    {
        var accountName = (request.Account ?? string.Empty).Trim();
        var password = request.Password ?? string.Empty;

        if (accountName.Length < 3 || password.Length < 4)
        {
            return Fail(ErrorCode.BadRequest, "아이디는 3자, 비밀번호는 4자 이상이어야 합니다");
        }

        await using var db = new GameDbContext(_dbOptions);
        var account = await db.Accounts.FirstOrDefaultAsync(a => a.Username == accountName, ct);
        var created = false;

        if (account is null)
        {
            if (!_options.AllowAutoRegistration)
            {
                return Fail(ErrorCode.InvalidCredentials, ErrorCodeText.Describe(ErrorCode.InvalidCredentials));
            }

            account = new Account
            {
                Username = accountName,
                PasswordHash = PasswordHasher.Hash(password),
                CreatedAtUtc = DateTime.UtcNow,
            };
            db.Accounts.Add(account);
            await db.SaveChangesAsync(ct);
            created = true;
        }
        else if (!PasswordHasher.Verify(password, account.PasswordHash))
        {
            return Fail(ErrorCode.InvalidCredentials, ErrorCodeText.Describe(ErrorCode.InvalidCredentials));
        }

        if (LoginAllowed is not null && !LoginAllowed())
        {
            return new AuthLoginResult(false, ErrorCode.Maintenance,
                ErrorCodeText.Describe(ErrorCode.Maintenance), string.Empty, account.Username, 0, false);
        }

        if (account.IsBanned && account.BanUntilUtc is not null && account.BanUntilUtc <= DateTime.UtcNow)
        {
            account.IsBanned = false;
            account.BanReason = string.Empty;
            account.BanUntilUtc = null;
            await db.SaveChangesAsync(ct);
        }

        if (account.IsBanned)
        {
            var reason = string.IsNullOrWhiteSpace(account.BanReason) ? string.Empty : $" ({account.BanReason})";
            return new AuthLoginResult(false, ErrorCode.AccountBanned,
                ErrorCodeText.Describe(ErrorCode.AccountBanned) + reason, string.Empty, account.Username, 0, false);
        }

        account.LastLoginAtUtc = DateTime.UtcNow;
        await db.SaveChangesAsync(ct);

        // A fresh login ends any session the account still holds in the game server.
        OnDuplicateLogin?.Invoke(account.Id, "다른 곳에서 로그인했습니다");

        var token = _tickets.IssueAuthToken(account.Id, account.Username);
        var characterCount = await db.Characters.CountAsync(c => c.AccountId == account.Id && c.DeletedAtUtc == null, ct);

        return new AuthLoginResult(true, ErrorCode.None,
            created ? "계정을 만들고 로그인했습니다" : "로그인 성공",
            token.Value, account.Username, characterCount, created);
    }

    public AuthTicketResponse SelectServer(AuthSelectServerRequest request, int serverId)
    {
        var token = _tickets.RedeemAuthToken(request.AuthToken);
        if (token is null)
        {
            return new AuthTicketResponse(false, ErrorCode.TicketInvalid,
                "인증 토큰이 만료되었습니다. 다시 로그인해 주세요", string.Empty, serverId,
                _options.ServerName, string.Empty, 0, 0);
        }

        var ticket = _tickets.IssueTicket(token.AccountId, token.AccountName);
        return new AuthTicketResponse(true, ErrorCode.None, "게임 서버로 접속하세요", ticket.Value,
            serverId, _options.ServerName, _options.PublicAddress, _options.Port, ticket.RemainingSeconds);
    }

    private static AuthLoginResult Fail(ErrorCode code, string message) =>
        new(false, code, message, string.Empty, string.Empty, 0, false);
}
