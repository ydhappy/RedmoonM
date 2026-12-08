using Xunit;

namespace RedmoonM.Tests;

using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using RedmoonM.Server;

public class RateLimitTests
{
    [Fact]
    public void Limiter_AllowsBurstThenBlocks()
    {
        var limiter = new RateLimiter();

        Assert.True(limiter.TryAcquire("chat", 3, 3, 1000));
        Assert.True(limiter.TryAcquire("chat", 3, 3, 1000));
        Assert.True(limiter.TryAcquire("chat", 3, 3, 1000));
        Assert.False(limiter.TryAcquire("chat", 3, 3, 1000));
    }

    [Fact]
    public void Limiter_RefillsOverTime()
    {
        var limiter = new RateLimiter();
        Assert.True(limiter.TryAcquire("chat", 1, 1, 0));
        Assert.False(limiter.TryAcquire("chat", 1, 1, 500));
        Assert.True(limiter.TryAcquire("chat", 1, 1, 1100));
    }

    [Fact]
    public void Limiter_KeepsBucketsSeparate()
    {
        var limiter = new RateLimiter();
        Assert.True(limiter.TryAcquire("chat", 1, 1, 0));
        Assert.False(limiter.TryAcquire("chat", 1, 1, 0));
        Assert.True(limiter.TryAcquire("move", 1, 1, 0));
    }

    [Fact]
    public async Task Chat_Burst_IsRateLimited()
    {
        using var fixture = new GameFixture();
        fixture.Options.ChatPerSecond = 3;
        var transport = new FakeTransport();
        var session = await Flow.JoinAsync(fixture.Core, transport, "spam01", "도배");

        for (var i = 0; i < 8; i++)
        {
            fixture.Core.Chat(session, new ChatRequest($"메시지 {i}", 1));
        }

        var errorFrame = transport.Last(Opcode.ErrorResult);
        Assert.False(errorFrame is null);
        var error = ErrorResult.Parse(errorFrame!.Value.Body);
        Assert.Equal(ErrorCode.RateLimited, error.Code);
        Assert.Equal(Opcode.Chat, error.RelatedOpcode);
    }

    [Fact]
    public async Task Chat_IsDeliveredToTheChannel()
    {
        using var fixture = new GameFixture();
        var first = new FakeTransport();
        var second = new FakeTransport();
        await Flow.JoinAsync(fixture.Core, first, "chat01", "첫째");
        await Flow.JoinAsync(fixture.Core, second, "chat02", "둘째");

        fixture.Core.Chat(fixture.Core.FindSessionByAccount(1)!, new ChatRequest("안녕하세요", 1));

        var broadcast = second.Last(Opcode.ChatBroadcast);
        Assert.False(broadcast is null);
        Assert.Equal("안녕하세요", ChatBroadcast.Parse(broadcast!.Value.Body).Text);
    }

    [Fact]
    public async Task Chat_OnAnotherChannel_IsNotDelivered()
    {
        using var fixture = new GameFixture();
        var first = new FakeTransport();
        var second = new FakeTransport();
        var a = await Flow.JoinAsync(fixture.Core, first, "chat03", "채널0", 0);
        await Flow.JoinAsync(fixture.Core, second, "chat04", "채널1", 1);

        fixture.Core.Chat(a, new ChatRequest("여기는 0번", 1));

        Assert.True(second.Count(Opcode.ChatBroadcast) == 0);
    }

    [Fact]
    public async Task Ping_ProducesPongWithServerTime()
    {
        var transport = new FakeTransport();
        using var fixture = new GameFixture();
        var session = await Flow.JoinAsync(fixture.Core, transport, "ping01", "핑구");

        fixture.Core.Ping(session, new PingRequest(424242));

        var pong = transport.Last(Opcode.Pong);
        Assert.False(pong is null);
        var parsed = PongResponse.Parse(pong!.Value.Body);
        Assert.Equal(424242, parsed.ClientTimeMs);
        Assert.True(parsed.ServerTimeMs > 0);
    }
}
