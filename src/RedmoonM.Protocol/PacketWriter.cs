using System.Buffers.Binary;
using System.Text;

namespace RedmoonM.Protocol;

/// <summary>Raised when a packet body cannot be read or written as declared.</summary>
public sealed class ProtocolException : Exception
{
    public ProtocolException(string message) : base(message) { }
    public ProtocolException(string message, Exception inner) : base(message, inner) { }
}

/// <summary>Little-endian body writer for packet payloads.</summary>
public sealed class PacketWriter
{
    private readonly MemoryStream _buffer;

    public PacketWriter(int capacity = 128) => _buffer = new MemoryStream(capacity);

    public int Length => (int)_buffer.Length;

    public void WriteByte(byte value) => _buffer.WriteByte(value);

    public void WriteBool(bool value) => _buffer.WriteByte(value ? (byte)1 : (byte)0);

    public void WriteUInt16(ushort value)
    {
        Span<byte> tmp = stackalloc byte[2];
        BinaryPrimitives.WriteUInt16LittleEndian(tmp, value);
        _buffer.Write(tmp);
    }

    public void WriteInt32(int value)
    {
        Span<byte> tmp = stackalloc byte[4];
        BinaryPrimitives.WriteInt32LittleEndian(tmp, value);
        _buffer.Write(tmp);
    }

    public void WriteInt64(long value)
    {
        Span<byte> tmp = stackalloc byte[8];
        BinaryPrimitives.WriteInt64LittleEndian(tmp, value);
        _buffer.Write(tmp);
    }

    /// <summary>Writes a ushort length prefix followed by UTF-8 bytes.</summary>
    public void WriteString(string? value)
    {
        value ??= string.Empty;
        if (value.Length > ProtocolConstants.MaxStringLength)
        {
            throw new ProtocolException($"string longer than {ProtocolConstants.MaxStringLength} characters");
        }

        var bytes = Encoding.UTF8.GetBytes(value);
        if (bytes.Length > ushort.MaxValue)
        {
            throw new ProtocolException("string too long for the wire format");
        }

        WriteUInt16((ushort)bytes.Length);
        _buffer.Write(bytes);
    }

    public byte[] ToArray() => _buffer.ToArray();
}
