using System.Buffers.Binary;

namespace RedmoonM.Protocol;

/// <summary>One decoded frame: protocol version, opcode and the raw body.</summary>
public readonly record struct FrameMessage(byte Version, Opcode Opcode, byte[] Body)
{
    public static FrameMessage Create(Opcode opcode, byte[] body) => new(ProtocolConstants.Version, opcode, body);
}

/// <summary>Encodes and validates length-prefixed frames.</summary>
public static class FrameCodec
{
    /// <summary>Builds a wire frame: [uint32 length][version][uint16 opcode][body].</summary>
    public static byte[] Encode(Opcode opcode, ReadOnlySpan<byte> body = default)
    {
        var payloadLength = ProtocolConstants.HeaderSize + body.Length;
        if (payloadLength > ProtocolConstants.MaxPayloadSize)
        {
            throw new ProtocolException($"payload of {payloadLength} bytes exceeds the {ProtocolConstants.MaxPayloadSize} byte limit");
        }

        var frame = new byte[ProtocolConstants.LengthPrefixSize + payloadLength];
        BinaryPrimitives.WriteUInt32LittleEndian(frame.AsSpan(0, 4), (uint)payloadLength);
        frame[4] = ProtocolConstants.Version;
        BinaryPrimitives.WriteUInt16LittleEndian(frame.AsSpan(5, 2), (ushort)opcode);
        body.CopyTo(frame.AsSpan(7));
        return frame;
    }

    /// <summary>
    /// Reads a single frame from the head of <paramref name="buffer"/>.
    /// Returns false with <paramref name="error"/> = Incomplete when more bytes are needed.
    /// </summary>
    public static bool TryReadFrame(
        ReadOnlySpan<byte> buffer,
        out FrameMessage message,
        out int consumed,
        out FrameError error)
    {
        message = default;
        consumed = 0;
        error = FrameError.None;

        if (buffer.Length < ProtocolConstants.LengthPrefixSize)
        {
            error = FrameError.Incomplete;
            return false;
        }

        var payloadLength = BinaryPrimitives.ReadUInt32LittleEndian(buffer.Slice(0, 4));
        if (payloadLength > ProtocolConstants.MaxPayloadSize)
        {
            error = FrameError.TooLarge;
            return false;
        }

        if (payloadLength < ProtocolConstants.MinPayloadSize)
        {
            error = FrameError.TooSmall;
            return false;
        }

        var total = ProtocolConstants.LengthPrefixSize + (int)payloadLength;
        if (buffer.Length < total)
        {
            error = FrameError.Incomplete;
            return false;
        }

        var version = buffer[4];
        if (version != ProtocolConstants.Version)
        {
            error = FrameError.VersionMismatch;
            consumed = total;
            return false;
        }

        var opcodeValue = BinaryPrimitives.ReadUInt16LittleEndian(buffer.Slice(5, 2));
        if (!Enum.IsDefined(typeof(Opcode), opcodeValue))
        {
            error = FrameError.UnknownOpcode;
            consumed = total;
            return false;
        }

        var body = buffer.Slice(7, (int)payloadLength - ProtocolConstants.HeaderSize).ToArray();
        message = new FrameMessage(version, (Opcode)opcodeValue, body);
        consumed = total;
        return true;
    }
}

/// <summary>
/// Incremental frame decoder for a stream socket. Feed it whatever arrived; it hands back whole frames.
/// After a fatal error it reports <see cref="IsFaulted"/> so the caller can drop the connection.
/// </summary>
public sealed class FrameDecoder
{
    private byte[] _buffer = new byte[8 * 1024];
    private int _count;

    public FrameError LastError { get; private set; }

    public bool IsFaulted => LastError is FrameError.TooLarge or FrameError.TooSmall
        or FrameError.VersionMismatch or FrameError.UnknownOpcode;

    public void Feed(ReadOnlySpan<byte> data)
    {
        if (_count + data.Length > _buffer.Length)
        {
            var target = _buffer.Length;
            while (target < _count + data.Length)
            {
                target *= 2;
            }

            Array.Resize(ref _buffer, target);
        }

        data.CopyTo(_buffer.AsSpan(_count));
        _count += data.Length;
    }

    public bool TryRead(out FrameMessage message)
    {
        message = default;
        if (_count == 0)
        {
            return false;
        }

        if (!FrameCodec.TryReadFrame(_buffer.AsSpan(0, _count), out message, out var consumed, out var error))
        {
            if (error != FrameError.Incomplete)
            {
                LastError = error;
            }

            return false;
        }

        _count -= consumed;
        if (_count > 0)
        {
            Buffer.BlockCopy(_buffer, consumed, _buffer, 0, _count);
        }

        return true;
    }

    /// <summary>Drops a rejected frame so the stream can continue after a recoverable error.</summary>
    public void Skip(int bytes)
    {
        if (bytes <= 0 || bytes > _count)
        {
            return;
        }

        _count -= bytes;
        if (_count > 0)
        {
            Buffer.BlockCopy(_buffer, bytes, _buffer, 0, _count);
        }
    }
}
