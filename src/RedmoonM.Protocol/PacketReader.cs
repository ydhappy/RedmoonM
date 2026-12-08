using System.Buffers.Binary;
using System.Text;

namespace RedmoonM.Protocol;

/// <summary>Little-endian body reader. Every read is bounds checked.</summary>
public sealed class PacketReader
{
    private readonly byte[] _buffer;
    private int _offset;

    public PacketReader(ReadOnlySpan<byte> body)
    {
        _buffer = body.ToArray();
        _offset = 0;
    }

    public int Remaining => _buffer.Length - _offset;

    public byte ReadByte()
    {
        Ensure(1);
        return _buffer[_offset++];
    }

    public bool ReadBool() => ReadByte() != 0;

    public ushort ReadUInt16()
    {
        Ensure(2);
        var value = BinaryPrimitives.ReadUInt16LittleEndian(_buffer.AsSpan(_offset, 2));
        _offset += 2;
        return value;
    }

    public int ReadInt32()
    {
        Ensure(4);
        var value = BinaryPrimitives.ReadInt32LittleEndian(_buffer.AsSpan(_offset, 4));
        _offset += 4;
        return value;
    }

    public long ReadInt64()
    {
        Ensure(8);
        var value = BinaryPrimitives.ReadInt64LittleEndian(_buffer.AsSpan(_offset, 8));
        _offset += 8;
        return value;
    }

    public string ReadString()
    {
        var length = ReadUInt16();
        Ensure(length);
        var value = Encoding.UTF8.GetString(_buffer, _offset, length);
        _offset += length;
        return value;
    }

    private void Ensure(int count)
    {
        if (count < 0 || _offset + count > _buffer.Length)
        {
            throw new ProtocolException($"packet body truncated: need {count} more byte(s), {Remaining} left");
        }
    }
}
