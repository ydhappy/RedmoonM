using RedmoonM.Persistence;
using RedmoonM.Protocol;
using RedmoonM.Server;
using RedmoonM.Server.Auth;
using RedmoonM.Server.Gm;
using Xunit;

namespace RedmoonM.Tests;

public class LoginServerTests
{
    private static AuthService Auth(GameFixture fixture, LoginTicketStore store) =>
        new(fixture.DbOptions, fixture.Options, store);

    [Fact]
    public async Task Auth_IssuesAuthToken_ThenOneTimeTicket()
    {
        using var fixture = new GameFixture();
        var store = new LoginTicketStore();
        var auth = Auth(fixture, store);

        var login = await auth.LoginAsync(new RedmoonM.Protocol.Messages.AuthLoginRequest("login01", "password1"));
        Assert.True(login.Success, login.Message);
        Assert.NotEmpty(login.AuthToken);
        Assert.True(login.AccountCreated);

        var ticket = auth.SelectServer(new RedmoonM.Protocol.Messages.AuthSelectServerRequest(login.AuthToken, 1), 1);
        Assert.True(ticket.Success);
        Assert.NotEmpty(ticket.Ticket);
        Assert.Equal(fixture.Options.Port, ticket.Port);

        // The auth token is consumed on first use.
        var second = auth.SelectServer(new RedmoonM.Protocol.Messages.AuthSelectServerRequest(login.AuthToken, 1), 1);
        Assert.False(second.Success);
        Assert.Equal(ErrorCode.TicketInvalid, second.Code);
    }

    [Fact]
    public async Task Ticket_LogsInWithoutPassword_AndCannotBeReused()
    {
        using var fixture = new GameFixture();
        // The game core must share the store so it can redeem the ticket.
        var auth = Auth(fixture, fixture.Core.Tickets);
        var login = await auth.LoginAsync(new RedmoonM.Protocol.Messages.AuthLoginRequest("ticket01", "password1"));
        var ticket = auth.SelectServer(new RedmoonM.Protocol.Messages.AuthSelectServerRequest(login.AuthToken, 1), 1);

        var result = await fixture.Core.LoginWithTicketAsync(
            new RedmoonM.Protocol.Messages.TicketLoginRequest(ticket.Ticket, string.Empty), new FakeTransport());
        Assert.True(result.Success, result.Message);
        Assert.Equal("ticket01", result.AccountName);

        var reused = await fixture.Core.LoginWithTicketAsync(
            new RedmoonM.Protocol.Messages.TicketLoginRequest(ticket.Ticket, string.Empty), new FakeTransport());
        Assert.False(reused.Success);
        Assert.Equal(ErrorCode.TicketInvalid, reused.Code);
    }

    [Fact]
    public async Task Ticket_UnknownValue_IsRejected()
    {
        using var fixture = new GameFixture();
        var result = await fixture.Core.LoginWithTicketAsync(
            new RedmoonM.Protocol.Messages.TicketLoginRequest("not-a-ticket", string.Empty), new FakeTransport());

        Assert.False(result.Success);
        Assert.Equal(ErrorCode.TicketInvalid, result.Code);
    }

    [Fact]
    public async Task LoginServer_RefusesBannedAccount()
    {
        using var fixture = new GameFixture();
        var store = new LoginTicketStore();
        var auth = Auth(fixture, store);
        await auth.LoginAsync(new RedmoonM.Protocol.Messages.AuthLoginRequest("banned01", "password1"));

        await using (var db = fixture.NewDbContext())
        {
            var account = db.Accounts.Single(a => a.Username == "banned01");
            account.IsBanned = true;
            account.BanReason = "검증";
            await db.SaveChangesAsync();
        }

        var again = await auth.LoginAsync(new RedmoonM.Protocol.Messages.AuthLoginRequest("banned01", "password1"));
        Assert.False(again.Success);
        Assert.Equal(ErrorCode.AccountBanned, again.Code);
    }

    [Fact]
    public async Task TemporaryBan_LiftsAfterItsWindow()
    {
        using var fixture = new GameFixture();
        var store = new LoginTicketStore();
        var auth = Auth(fixture, store);

        await using (var db = fixture.NewDbContext())
        {
            db.Accounts.Add(new RedmoonM.Persistence.Entities.Account
            {
                Username = "tempban",
                PasswordHash = PasswordHasher.Hash("password1"),
                CreatedAtUtc = DateTime.UtcNow,
                IsBanned = true,
                BanReason = "5분 정지",
                BanUntilUtc = DateTime.UtcNow.AddMinutes(-1),
            });
            await db.SaveChangesAsync();
        }

        var result = await auth.LoginAsync(new RedmoonM.Protocol.Messages.AuthLoginRequest("tempban", "password1"));
        Assert.True(result.Success, result.Message);

        await using var check = fixture.NewDbContext();
        Assert.False(check.Accounts.Single(a => a.Username == "tempban").IsBanned);
    }

    [Fact]
    public async Task Phase_Draining_BlocksGameLogin()
    {
        using var fixture = new GameFixture();
        await fixture.Core.SetPhaseAsync(ServerPhase.Draining, "test");

        var result = await fixture.Core.LoginAsync(new RedmoonM.Protocol.Messages.LoginRequest("phase01", "password1", string.Empty),
            new FakeTransport());

        Assert.False(result.Success);
        Assert.Equal(ErrorCode.Maintenance, result.Code);

        await fixture.Core.SetPhaseAsync(ServerPhase.Online, "test");
        var after = await fixture.Core.LoginAsync(new RedmoonM.Protocol.Messages.LoginRequest("phase01", "password1", string.Empty),
            new FakeTransport());
        Assert.True(after.Success);
    }

    [Fact]
    public async Task Phase_Draining_BlocksLoginServerToo()
    {
        using var fixture = new GameFixture();
        var store = new LoginTicketStore();
        var auth = Auth(fixture, store);
        auth.LoginAllowed = () => fixture.Core.LoginAllowed;
        await fixture.Core.SetPhaseAsync(ServerPhase.Draining, "test");

        var result = await auth.LoginAsync(new RedmoonM.Protocol.Messages.AuthLoginRequest("drain01", "password1"));
        Assert.False(result.Success);
        Assert.Equal(ErrorCode.Maintenance, result.Code);
    }

    [Fact]
    public async Task DuplicateLogin_ClosesThePreviousSession()
    {
        using var fixture = new GameFixture();
        var store = new LoginTicketStore();
        var auth = Auth(fixture, store);

        var firstTransport = new FakeTransport();
        var first = await fixture.Core.LoginAsync(new RedmoonM.Protocol.Messages.LoginRequest("dup01", "password1", string.Empty), firstTransport);
        Assert.True(first.Success);
        var oldSession = fixture.Core.FindSessionByAccount(fixture.Core.FindSessionByToken(first.SessionToken)!.AccountId)!;

        var second = await fixture.Core.LoginAsync(new RedmoonM.Protocol.Messages.LoginRequest("dup01", "password1", string.Empty), new FakeTransport());
        Assert.True(second.Success);
        Assert.True(oldSession.IsClosed);
        Assert.True(firstTransport.Closed);
        Assert.NotEqual(first.SessionToken, second.SessionToken);
    }

    [Fact]
    public void TicketStore_PrunesExpiredEntries()
    {
        var store = new LoginTicketStore(TimeSpan.FromMilliseconds(1), TimeSpan.FromMilliseconds(1));
        store.IssueAuthToken(1, "a");
        store.IssueTicket(1, "a");
        Thread.Sleep(20);
        var removed = store.Prune();
        Assert.Equal(2, removed);
        Assert.Equal(0, store.TicketCount);
    }
}
