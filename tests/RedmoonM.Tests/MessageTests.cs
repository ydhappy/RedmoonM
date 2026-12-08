using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using Xunit;

namespace RedmoonM.Tests;

public class MessageTests
{
    [Fact]
    public void LoginRequest_RoundTrips()
    {
        var request = new LoginRequest("yudam", "secret12", "resume-token");
        var parsed = LoginRequest.Parse(request.Encode());

        Assert.Equal(request, parsed);
    }

    [Fact]
    public void LoginResult_RoundTrips()
    {
        var result = new LoginResult(true, ErrorCode.None, "ok", "token", "yudam", 3, false);
        var parsed = LoginResult.Parse(result.Encode());

        Assert.True(parsed.Success);
        Assert.Equal("token", parsed.SessionToken);
        Assert.Equal(3, parsed.CharacterCount);
    }

    [Fact]
    public void CharacterList_RoundTrips()
    {
        var list = new CharacterListResponse(new[]
        {
            new CharacterSummary(7, "달빛", 1, 12, 34, 100, 120, 5000, 1, "길드"),
            new CharacterSummary(8, "Sim01", 0, 1, 0, 120, 120, 0, 1, string.Empty),
        }, "목록", ErrorCode.None);

        var parsed = CharacterListResponse.Parse(list.Encode());

        Assert.Equal(2, parsed.Characters.Count);
        Assert.Equal("달빛", parsed.Characters[0].Name);
        Assert.Equal(5000, parsed.Characters[0].Gold);
        Assert.Equal(8, parsed.Characters[1].Id);
    }

    [Fact]
    public void EnterWorldResult_RoundTrips()
    {
        var result = new EnterWorldResult(true, ErrorCode.None, "환영", 101, 5, "달빛", 2, 7, 120, 150, 180, 40, 60,
            12345, 1, 2, 30, 40);
        var parsed = EnterWorldResult.Parse(result.Encode());

        Assert.Equal(result, parsed);
    }

    [Fact]
    public void WorldSnapshot_RoundTrips()
    {
        var snapshot = new WorldSnapshot(42, 1000, 101, 90, 120, 30, 60, 12, 3, 700, 10, 20, 1, 1, 2,
            new[]
            {
                new EntitySnapshot(101, EntitySnapshot.KindPlayer, "달빛", 10, 20, 90, 120, 3),
                new EntitySnapshot(202, EntitySnapshot.KindMonster, "들늑대", 12, 21, 5, 40, 1),
            },
            new[] { "들늑대 처치 · +20 EXP" });

        var parsed = WorldSnapshot.Parse(snapshot.Encode());

        Assert.Equal(snapshot.Tick, parsed.Tick);
        Assert.Equal(2, parsed.Entities.Count);
        Assert.Equal(EntitySnapshot.KindMonster, parsed.Entities[1].Kind);
        Assert.Single(parsed.Events);
        Assert.Equal(700, parsed.Gold);
    }

    [Fact]
    public void TruncatedBody_ThrowsProtocolException()
    {
        var body = new LoginRequest("abc", "defg", string.Empty).Encode();
        var truncated = body.AsSpan(0, body.Length - 3).ToArray();

        Assert.Throws<ProtocolException>(() => LoginRequest.Parse(truncated));
    }

    [Fact]
    public void ChatBroadcast_RoundTrips()
    {
        var message = new ChatBroadcast(ChatBroadcast.ScopeSystem, "운영자", "점검 5분 전", 777);
        var parsed = ChatBroadcast.Parse(message.Encode());

        Assert.Equal(ChatBroadcast.ScopeSystem, parsed.Scope);
        Assert.Equal("점검 5분 전", parsed.Text);
        Assert.Equal(777, parsed.ServerTimeMs);
    }
}
