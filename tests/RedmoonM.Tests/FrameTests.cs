using System.Buffers.Binary;
using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using Xunit;

namespace RedmoonM.Tests;

public class FrameTests
{
    [Fact]
    public void Encode_WritesLengthVersionAndOpcode()
    {
        var body = new byte[] { 1, 2, 3 };
        var frame = FrameCodec.Encode(Opcode.Ping, body);

        Assert.Equal(7 + body.Length, frame.Length);
        Assert.Equal((uint)(ProtocolConstants.HeaderSize + body.Length), BinaryPrimitives.ReadUInt32LittleEndian(frame));
        Assert.Equal(ProtocolConstants.Version, frame[4]);
        Assert.Equal((ushort)Opcode.Ping, BinaryPrimitives.ReadUInt16LittleEndian(frame.AsSpan(5, 2)));
    }

    [Fact]
    public void Decode_RoundTripsOpcodeAndBody()
    {
        var body = new byte[] { 9, 8, 7, 6 };
        var frame = FrameCodec.Encode(Opcode.Chat, body);

        Assert.True(FrameCodec.TryReadFrame(frame, out var message, out var consumed, out var error));
        Assert.Equal(FrameError.None, error);
        Assert.Equal(frame.Length, consumed);
        Assert.Equal(Opcode.Chat, message.Opcode);
        Assert.Equal(body, message.Body);
    }

    [Fact]
    public void Decode_TruncatedPayload_NeedsMoreData()
    {
        var frame = FrameCodec.Encode(Opcode.Move, new byte[] { 1, 2, 3, 4, 5, 6 });
        var partial = frame.AsSpan(0, frame.Length - 2).ToArray();

        Assert.False(FrameCodec.TryReadFrame(partial, out _, out var consumed, out var error));
        Assert.Equal(FrameError.Incomplete, error);
        Assert.Equal(0, consumed);
    }

    [Fact]
    public void Decode_HeaderOnly_IsIncomplete()
    {
        Assert.False(FrameCodec.TryReadFrame(new byte[] { 1, 0 }, out _, out _, out var error));
        Assert.Equal(FrameError.Incomplete, error);
    }

    [Fact]
    public void Decode_LengthAboveLimit_IsRejected()
    {
        var buffer = new byte[8];
        BinaryPrimitives.WriteUInt32LittleEndian(buffer, (uint)(ProtocolConstants.MaxPayloadSize + 1));

        Assert.False(FrameCodec.TryReadFrame(buffer, out _, out _, out var error));
        Assert.Equal(FrameError.TooLarge, error);
    }

    [Fact]
    public void Decode_LengthBelowHeader_IsRejected()
    {
        var buffer = new byte[8];
        BinaryPrimitives.WriteUInt32LittleEndian(buffer, 2);

        Assert.False(FrameCodec.TryReadFrame(buffer, out _, out _, out var error));
        Assert.Equal(FrameError.TooSmall, error);
    }

    [Fact]
    public void Decode_WrongProtocolVersion_IsRejected()
    {
        var frame = FrameCodec.Encode(Opcode.Login);
        frame[4] = 99;

        Assert.False(FrameCodec.TryReadFrame(frame, out _, out var consumed, out var error));
        Assert.Equal(FrameError.VersionMismatch, error);
        Assert.Equal(frame.Length, consumed);
    }

    [Fact]
    public void Decode_UnknownOpcode_IsRejected()
    {
        var frame = FrameCodec.Encode(Opcode.Login);
        BinaryPrimitives.WriteUInt16LittleEndian(frame.AsSpan(5, 2), 4242);

        Assert.False(FrameCodec.TryReadFrame(frame, out _, out _, out var error));
        Assert.Equal(FrameError.UnknownOpcode, error);
    }

    [Fact]
    public void Encode_PayloadOverLimit_Throws()
    {
        Assert.Throws<ProtocolException>(() => FrameCodec.Encode(Opcode.Chat, new byte[ProtocolConstants.MaxPayloadSize]));
    }

    [Fact]
    public void Decoder_HandlesFrameSplitAcrossFeeds()
    {
        var frame = FrameCodec.Encode(Opcode.Chat, new ChatRequest("hello", 1).Encode());
        var decoder = new FrameDecoder();

        decoder.Feed(frame.AsSpan(0, 3));
        Assert.False(decoder.TryRead(out _));

        decoder.Feed(frame.AsSpan(3));
        Assert.True(decoder.TryRead(out var message));
        Assert.Equal(Opcode.Chat, message.Opcode);
        Assert.Equal("hello", ChatRequest.Parse(message.Body).Text);
    }

    [Fact]
    public void Decoder_HandlesTwoFramesInOneBuffer()
    {
        var first = FrameCodec.Encode(Opcode.Ping, new PingRequest(1).Encode());
        var second = FrameCodec.Encode(Opcode.Chat, new ChatRequest("x", 0).Encode());
        var combined = first.Concat(second).ToArray();

        var decoder = new FrameDecoder();
        decoder.Feed(combined);

        Assert.True(decoder.TryRead(out var a));
        Assert.True(decoder.TryRead(out var b));
        Assert.False(decoder.TryRead(out _));

        Assert.Equal(Opcode.Ping, a.Opcode);
        Assert.Equal(Opcode.Chat, b.Opcode);
    }

    [Fact]
    public void Decoder_MarksItselfFaultedAfterFatalError()
    {
        var frame = FrameCodec.Encode(Opcode.Ping);
        frame[4] = 7;

        var decoder = new FrameDecoder();
        decoder.Feed(frame);
        Assert.False(decoder.TryRead(out _));
        Assert.True(decoder.IsFaulted);
        Assert.Equal(FrameError.VersionMismatch, decoder.LastError);
    }
}
