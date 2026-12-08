using Microsoft.EntityFrameworkCore;
using RedmoonM.Persistence;
using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using Xunit;

namespace RedmoonM.Tests;

public class AuthTests
{
    [Fact]
    public async Task Login_AutoRegistersUnknownAccount()
    {
        using var fixture = new GameFixture();
        var result = await fixture.Core.LoginAsync(new LoginRequest("newbie", "password1", string.Empty), new FakeTransport());

        Assert.True(result.Success);
        Assert.True(result.AccountCreated);
        Assert.Equal(0, result.CharacterCount);

        await using var db = fixture.NewDbContext();
        var account = await db.Accounts.SingleAsync(a => a.Username == "newbie");
        Assert.True(PasswordHasher.Verify("password1", account.PasswordHash));
    }

    [Fact]
    public async Task Login_WithWrongPassword_IsRejected()
    {
        using var fixture = new GameFixture();
        await fixture.Core.LoginAsync(new LoginRequest("yudam", "password1", string.Empty), new FakeTransport());

        var result = await fixture.Core.LoginAsync(new LoginRequest("yudam", "wrong-pass", string.Empty), new FakeTransport());

        Assert.False(result.Success);
        Assert.Equal(ErrorCode.InvalidCredentials, result.Code);
    }

    [Fact]
    public async Task Login_ShortCredentials_AreRejected()
    {
        using var fixture = new GameFixture();
        var result = await fixture.Core.LoginAsync(new LoginRequest("ab", "123", string.Empty), new FakeTransport());

        Assert.False(result.Success);
        Assert.Equal(ErrorCode.BadRequest, result.Code);
    }

    [Fact]
    public async Task Login_BannedAccount_IsRejected()
    {
        using var fixture = new GameFixture();
        await fixture.Core.LoginAsync(new LoginRequest("banned", "password1", string.Empty), new FakeTransport());

        await using (var db = fixture.NewDbContext())
        {
            var account = await db.Accounts.SingleAsync(a => a.Username == "banned");
            account.IsBanned = true;
            account.BanReason = "운영 정책 위반";
            await db.SaveChangesAsync();
        }

        var result = await fixture.Core.LoginAsync(new LoginRequest("banned", "password1", string.Empty), new FakeTransport());

        Assert.False(result.Success);
        Assert.Equal(ErrorCode.AccountBanned, result.Code);
        Assert.Contains("운영 정책 위반", result.Message);
    }

    [Fact]
    public async Task Login_WithResumeToken_ReattachesTheSession()
    {
        using var fixture = new GameFixture();
        var first = await fixture.Core.LoginAsync(new LoginRequest("resumer", "password1", string.Empty), new FakeTransport());
        Assert.True(first.Success);

        var secondTransport = new FakeTransport();
        var second = await fixture.Core.LoginAsync(new LoginRequest("resumer", "password1", first.SessionToken), secondTransport);

        Assert.True(second.Success);
        Assert.Equal(first.SessionToken, second.SessionToken);
        Assert.Same(secondTransport, fixture.Core.FindSessionByToken(first.SessionToken)!.Transport);
    }

    [Fact]
    public async Task CreateCharacter_RejectsDuplicateName()
    {
        using var fixture = new GameFixture();
        var session = await Flow.LoginAsync(fixture.Core, new FakeTransport());
        await Flow.CreateCharacterAsync(fixture.Core, session, "달빛");

        var other = await Flow.LoginAsync(fixture.Core, new FakeTransport(), "tester02");
        var result = await fixture.Core.CreateCharacterAsync(other, new CreateCharacterRequest("달빛", 1));

        Assert.Equal(ErrorCode.DuplicateCharacterName, result.Code);
        Assert.Empty(result.Characters);
    }

    [Theory]
    [InlineData("a")]
    [InlineData("이름에 공백")]
    [InlineData("thisnameiswaytoolong")]
    [InlineData("!@#$")]
    public async Task CreateCharacter_RejectsInvalidName(string name)
    {
        using var fixture = new GameFixture();
        var session = await Flow.LoginAsync(fixture.Core, new FakeTransport());

        var result = await fixture.Core.CreateCharacterAsync(session, new CreateCharacterRequest(name, 0));

        Assert.Equal(ErrorCode.InvalidCharacterName, result.Code);
    }

    [Fact]
    public async Task CreateCharacter_EmptyName_ReturnsExistingList()
    {
        using var fixture = new GameFixture();
        var session = await Flow.LoginAsync(fixture.Core, new FakeTransport());
        await Flow.CreateCharacterAsync(fixture.Core, session, "Tester");

        var result = await fixture.Core.CreateCharacterAsync(session, new CreateCharacterRequest(string.Empty, 0));

        Assert.Equal(ErrorCode.None, result.Code);
        Assert.Single(result.Characters);
        Assert.Equal("Tester", result.Characters[0].Name);
    }

    [Fact]
    public async Task CreateCharacter_EnforcesAccountLimit()
    {
        using var fixture = new GameFixture();
        fixture.Options.MaxCharactersPerAccount = 2;
        var session = await Flow.LoginAsync(fixture.Core, new FakeTransport());

        await Flow.CreateCharacterAsync(fixture.Core, session, "첫째");
        await Flow.CreateCharacterAsync(fixture.Core, session, "둘째");
        var third = await fixture.Core.CreateCharacterAsync(session, new CreateCharacterRequest("셋째", 0));

        Assert.Equal(ErrorCode.CharacterLimitReached, third.Code);
    }

    [Fact]
    public async Task CreateCharacter_PersistsClassAndStartingStats()
    {
        using var fixture = new GameFixture();
        var session = await Flow.LoginAsync(fixture.Core, new FakeTransport());
        var result = await fixture.Core.CreateCharacterAsync(session, new CreateCharacterRequest("마법사", 2));

        var created = Assert.Single(result.Characters);
        Assert.Equal((byte)2, created.Class);
        Assert.Equal(1, created.Level);
        Assert.Equal(fixture.Options.StartingHp, created.MaxHp);

        await using var db = fixture.NewDbContext();
        var row = await db.Characters.SingleAsync(c => c.Name == "마법사");
        Assert.Equal(fixture.Options.StartingHp, row.Hp);
    }
}
