using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using RedmoonM.Server;
using RedmoonM.Server.World;
using Xunit;

namespace RedmoonM.Tests;

public class WorldTests
{
    [Fact]
    public async Task EnterWorld_AddsPlayerToTheWorld()
    {
        using var fixture = new GameFixture();
        var transport = new FakeTransport();
        var session = await Flow.JoinAsync(fixture.Core, transport, "world01", "달빛");

        Assert.True(session.InWorld);
        Assert.NotNull(session.Entity);
        Assert.Equal(1, fixture.Core.World.PlayerCount);
        Assert.Equal(1, fixture.Core.OnlinePlayers);
    }

    [Fact]
    public async Task EnterWorld_WithForeignCharacter_IsRejected()
    {
        using var fixture = new GameFixture();
        var owner = await Flow.LoginAsync(fixture.Core, new FakeTransport(), "owner01");
        var characterId = await Flow.CreateCharacterAsync(fixture.Core, owner, "주인");

        var intruder = await Flow.LoginAsync(fixture.Core, new FakeTransport(), "intruder01");
        var result = await fixture.Core.EnterWorldAsync(intruder, new EnterWorldRequest(characterId, 0));

        Assert.False(result.Success);
        Assert.Equal(ErrorCode.CharacterNotFound, result.Code);
    }

    [Fact]
    public async Task EnterWorld_ClampsChannelIntoRange()
    {
        using var fixture = new GameFixture();
        var session = await Flow.LoginAsync(fixture.Core, new FakeTransport(), "chan01");
        var characterId = await Flow.CreateCharacterAsync(fixture.Core, session, "채널");

        var result = await fixture.Core.EnterWorldAsync(session, new EnterWorldRequest(characterId, 99));

        Assert.True(result.Success);
        Assert.Equal(4, result.Channel);
    }

    [Fact]
    public async Task Move_UpdatesPositionWithinStepLimit()
    {
        using var fixture = new GameFixture();
        var session = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "move01", "이동");
        var startX = session.Entity!.X;
        var startY = session.Entity.Y;

        var accepted = fixture.Core.ValidateMove(session, new MoveRequest(startX + 3, startY + 2, 1));

        Assert.NotNull(accepted);
        Assert.Equal(startX + 3, session.Entity!.X);
        Assert.Equal(startY + 2, session.Entity.Y);
    }

    [Fact]
    public async Task Move_RejectsTeleport()
    {
        using var fixture = new GameFixture();
        var session = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "move02", "순간이동");
        var startX = session.Entity!.X;

        var accepted = fixture.Core.ValidateMove(session, new MoveRequest(startX + 50, session.Entity.Y, 2));

        Assert.Null(accepted);
        Assert.Equal(startX, session.Entity!.X);
    }

    [Fact]
    public async Task Move_ClampsToMapBounds()
    {
        using var fixture = new GameFixture();
        var session = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "move03", "경계");
        session.Entity!.X = 254;

        fixture.Core.ValidateMove(session, new MoveRequest(9999, session.Entity.Y, 3));

        Assert.Equal(fixture.Options.MapWidth - 1, session.Entity!.X);
    }

    [Fact]
    public async Task Snapshot_ContainsSelfAndDropsDistantEntities()
    {
        using var fixture = new GameFixture(templates: Array.Empty<MonsterTemplate>());
        var me = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "snap01", "나야");
        var other = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "snap02", "남자");

        other.Entity!.X = me.Entity!.X + 100;
        other.Entity.Y = me.Entity.Y + 100;

        var snapshot = fixture.Core.BuildSnapshot(me, ServerMetrics.NowMs());

        Assert.Equal(me.Entity.Id, snapshot.SelfEntityId);
        Assert.Single(snapshot.Entities);
        Assert.Equal(me.Entity.Id, snapshot.Entities[0].EntityId);
    }

    [Fact]
    public async Task Snapshot_IncludesNearbyPlayers()
    {
        using var fixture = new GameFixture(templates: Array.Empty<MonsterTemplate>());
        var me = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "snap03", "나야");
        var friend = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "snap04", "친구");

        friend.Entity!.X = me.Entity!.X + 2;
        friend.Entity.Y = me.Entity.Y + 1;

        var snapshot = fixture.Core.BuildSnapshot(me, ServerMetrics.NowMs());

        Assert.Equal(2, snapshot.Entities.Count);
        Assert.Contains(snapshot.Entities, e => e.Name == "친구");
    }

    [Fact]
    public async Task OnTransportClosed_RemovesPlayerFromWorld()
    {
        using var fixture = new GameFixture();
        var transport = new FakeTransport();
        var session = await Flow.JoinAsync(fixture.Core, transport, "close01", "종료");

        fixture.Core.OnTransportClosed(session);

        Assert.Equal(0, fixture.Core.World.PlayerCount);
        Assert.True(session.IsClosed);
        Assert.Null(session.Entity);
    }

    [Fact]
    public async Task KickAccount_ClosesTheTransport()
    {
        using var fixture = new GameFixture();
        var transport = new FakeTransport();
        var session = await Flow.JoinAsync(fixture.Core, transport, "kick01", "강퇴");

        var kicked = fixture.Core.KickAccount(session.AccountId, "점검");

        Assert.True(kicked);
        Assert.True(transport.Closed);
        Assert.Equal(0, fixture.Core.OnlinePlayers);
    }
}
