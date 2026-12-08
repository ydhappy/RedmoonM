using System.Buffers.Binary;

namespace RedmoonM.Protocol.Messages;

/// <summary>플레이어가 연결된 맵으로 이동을 요청한다(seed maps.json connections).</summary>
public sealed record ChangeMapRequest(int TargetMapId)
{
    public byte[] Encode()
    {
        var buffer = new byte[4];
        BinaryPrimitives.WriteInt32LittleEndian(buffer, TargetMapId);
        return buffer;
    }

    public static ChangeMapRequest Parse(ReadOnlySpan<byte> body) => new(
        body.Length >= 4 ? BinaryPrimitives.ReadInt32LittleEndian(body) : 0);
}

/// <summary>맵 이동 결과(새 좌표 포함).</summary>
public sealed record MapChangeResult(bool Success, ErrorCode Code, string Message, int MapId, string MapName, int X, int Y)
{
    public byte[] Encode()
    {
        var writer = new PacketWriter(96);
        writer.WriteBool(Success);
        writer.WriteUInt16((ushort)Code);
        writer.WriteString(Message);
        writer.WriteInt32(MapId);
        writer.WriteString(MapName);
        writer.WriteInt32(X);
        writer.WriteInt32(Y);
        return writer.ToArray();
    }

    public static MapChangeResult Parse(ReadOnlySpan<byte> body)
    {
        var reader = new PacketReader(body);
        return new MapChangeResult(reader.ReadBool(), (ErrorCode)reader.ReadUInt16(), reader.ReadString(),
            reader.ReadInt32(), reader.ReadString(), reader.ReadInt32(), reader.ReadInt32());
    }
}
