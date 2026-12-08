using Microsoft.EntityFrameworkCore;
using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using RedmoonM.Server;
using Xunit;

namespace RedmoonM.Tests;

/// <summary>
/// Regression tests for the two defects reported from the live server:
/// 1. resume logins never re-bound the session to a link/index, so no snapshot ever arrived;
/// 2. a reconnect reset the character to the spawn point because the position was not persisted.
/// </summary>
public class ReconnectTests
{
    private static async Task<(GameSession Session, long CharacterId)> EnterAsync(GameCore core, FakeTransport transport,
        string account, string character)
    {
        var login = await core.LoginAsync(new LoginRequest(account, "password1", string.Empty), transport);
        Assert.True(login.Success, login.Message);
        var session = core.FindSessionByToken(login.SessionToken)!;

        var created = await core.CreateCharacterAsync(session, new CreateCharacterRequest(character, 0));
        var characterId = created.Characters.Single(c => c.Name == character).Id;
        var enter = await core.EnterWorldAsync(session, new EnterWorldRequest(characterId, 0));
        Assert.True(enter.Success, enter.Message);
        return (session, characterId);
    }

    [Fact]
    public async Task Resume_ReceivesWorldSnapshotWithinSixSeconds()
    {
        using var fixture = new GameFixture();
        var firstTransport = new FakeTransport();
        var (session, characterId) = await EnterAsync(fixture.Core, firstTransport, "resume01", "재접속");

        fixture.Core.OnTransportClosed(session, firstTransport);
        Assert.False(session.InWorld);

        var secondTransport = new FakeTransport();
        var resumed = await fixture.Core.LoginAsync(
            new LoginRequest("resume01", string.Empty, session.Token), secondTransport);
        Assert.True(resumed.Success, resumed.Message);
        Assert.Equal(session.Token, resumed.SessionToken);

        var enter = await fixture.Core.EnterWorldAsync(session, new EnterWorldRequest(characterId, 0));
        Assert.True(enter.Success, enter.Message);

        // The first snapshot must arrive immediately, not on a later snapshot tick.
        var snapshot = secondTransport.Last(Opcode.WorldSnapshot);
        Assert.NotNull(snapshot);
        var parsed = WorldSnapshot.Parse(snapshot!.Value.Body);
        Assert.Equal(session.Entity!.Id, parsed.SelfEntityId);
    }

    [Fact]
    public async Task Resume_MoveIsAcceptedAndReflectedInTheNextSnapshot()
    {
        using var fixture = new GameFixture();
        var firstTransport = new FakeTransport();
        var (session, characterId) = await EnterAsync(fixture.Core, firstTransport, "resume02", "이동재접속");

        fixture.Core.OnTransportClosed(session, firstTransport);

        var secondTransport = new FakeTransport();
        await fixture.Core.LoginAsync(new LoginRequest("resume02", string.Empty, session.Token), secondTransport);
        await fixture.Core.EnterWorldAsync(session, new EnterWorldRequest(characterId, 0));

        var startX = session.Entity!.X;
        var startY = session.Entity.Y;
        var accepted = fixture.Core.ValidateMove(session, new MoveRequest(startX + 3, startY + 2, 1));

        Assert.NotNull(accepted);
        Assert.Equal(startX + 3, session.Entity.X);
        Assert.Equal(startY + 2, session.Entity.Y);

        // Snapshot cadence is every other tick, so give the loop a few steps.
        for (var i = 0; i < 3; i++)
        {
            fixture.Core.Tick(ServerMetrics.NowMs());
        }

        var last = secondTransport.Last(Opcode.WorldSnapshot);
        Assert.NotNull(last);
        var parsed = WorldSnapshot.Parse(last!.Value.Body);
        Assert.Equal(startX + 3, parsed.X);
        Assert.Equal(startY + 2, parsed.Y);
    }

    [Fact]
    public async Task Resume_KeepsCoordinates_AndPersistsThemToTheDatabase()
    {
        using var fixture = new GameFixture();
        var firstTransport = new FakeTransport();
        var (session, characterId) = await EnterAsync(fixture.Core, firstTransport, "resume03", "좌표유지");

        var targetX = session.Entity!.X + 5;
        var targetY = session.Entity.Y - 4;
        fixture.Core.ValidateMove(session, new MoveRequest(targetX, targetY, 1));

        fixture.Core.OnTransportClosed(session, firstTransport);

        await using (var db = fixture.NewDbContext())
        {
            var row = db.Characters.Single(c => c.Id == characterId);
            Assert.Equal(targetX, row.X);
            Assert.Equal(targetY, row.Y);
            Assert.NotNull(row.LastSeenUtc);
        }

        var secondTransport = new FakeTransport();
        await fixture.Core.LoginAsync(new LoginRequest("resume03", string.Empty, session.Token), secondTransport);
        var enter = await fixture.Core.EnterWorldAsync(session, new EnterWorldRequest(characterId, 0));

        Assert.True(enter.Success);
        Assert.Equal(targetX, enter.X);
        Assert.Equal(targetY, enter.Y);
        Assert.NotNull(secondTransport.Last(Opcode.WorldSnapshot));
    }

    [Fact]
    public async Task TenConsecutiveReconnects_AllSucceedWithASnapshot()
    {
        using var fixture = new GameFixture();
        var transport = new FakeTransport();
        var (session, characterId) = await EnterAsync(fixture.Core, transport, "resume04", "열번재접속");

        for (var i = 0; i < 10; i++)
        {
            var closing = transport;
            fixture.Core.OnTransportClosed(session, closing);

            transport = new FakeTransport();
            var resumed = await fixture.Core.LoginAsync(
                new LoginRequest("resume04", string.Empty, session.Token), transport);
            Assert.True(resumed.Success, $"resume #{i + 1}: {resumed.Message}");

            var enter = await fixture.Core.EnterWorldAsync(session, new EnterWorldRequest(characterId, 0));
            Assert.True(enter.Success, $"enter #{i + 1}: {enter.Message}");
            Assert.NotNull(transport.Last(Opcode.WorldSnapshot));

            // Move a little so the coordinates differ between rounds.
            var x = session.Entity!.X + 1;
            var y = session.Entity.Y + 1;
            Assert.NotNull(fixture.Core.ValidateMove(session, new MoveRequest(x, y, (ushort)(i + 2))));
        }

        Assert.Equal(10, fixture.Core.Metrics.TotalReconnects);
        Assert.True(fixture.Core.OnlinePlayers >= 1);
    }

    [Fact]
    public async Task Resume_WithAnUnclosedPreviousLink_LeavesExactlyOneLiveLink()
    {
        using var fixture = new GameFixture();
        var firstTransport = new FakeTransport();
        var login = await fixture.Core.LoginAsync(new LoginRequest("resume05", "password1", string.Empty), firstTransport);
        var session = fixture.Core.FindSessionByToken(login.SessionToken)!;

        var firstLink = Guid.NewGuid();
        fixture.Core.BindLink(session, firstLink, firstTransport, () => firstTransport.Close("세션 이전"));
        Assert.Equal(firstLink, session.LinkId);

        // The previous socket is still open (no OnTransportClosed call): a resume must retire it.
        var secondTransport = new FakeTransport();
        var resumed = await fixture.Core.LoginAsync(new LoginRequest("resume05", string.Empty, session.Token), secondTransport);

        Assert.True(resumed.Success);
        Assert.True(firstTransport.Closed);
        Assert.Same(secondTransport, session.Transport);

        var secondLink = Guid.NewGuid();
        fixture.Core.BindLink(session, secondLink, secondTransport, () => secondTransport.Close("세션 이전"));
        Assert.Equal(secondLink, session.LinkId);
        Assert.False(secondTransport.Closed);
    }

    [Fact]
    public async Task StaleCloseFromTheOldSocket_DoesNotTearDownTheResumedSession()
    {
        using var fixture = new GameFixture();
        var firstTransport = new FakeTransport();
        var (session, characterId) = await EnterAsync(fixture.Core, firstTransport, "resume06", "늦은종료");

        var resumedTransport = new FakeTransport();
        await fixture.Core.LoginAsync(new LoginRequest("resume06", string.Empty, session.Token), resumedTransport);
        await fixture.Core.EnterWorldAsync(session, new EnterWorldRequest(characterId, 0));

        // The old socket's FIN arrives after the resume completed.
        fixture.Core.OnTransportClosed(session, firstTransport);

        Assert.True(session.InWorld);
        Assert.False(session.IsClosed);
        Assert.Equal(1, fixture.Core.OnlinePlayers);
    }
}
