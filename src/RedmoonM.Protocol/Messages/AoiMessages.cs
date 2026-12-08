namespace RedmoonM.Protocol.Messages;

/// <summary>
/// S→C: 관심 영역(AOI)에 새로 들어온 엔티티 목록. 표준 SV-05 의 "진입 델타"이며,
/// <see cref="WorldSnapshot"/> 은 관심 영역 안의 엔티티만 싣는다.
/// </summary>
public sealed record EntityEnter(IReadOnlyList<EntitySnapshot> Entities)
{
    public byte[] Encode()
    {
        var w = new PacketWriter(64 + Entities.Count * 32);
        w.WriteInt32(Entities.Count);
        foreach (var entity in Entities)
        {
            entity.Write(w);
        }

        return w.ToArray();
    }

    public static EntityEnter Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        var count = r.ReadInt32();
        if (count < 0 || count > 256)
        {
            throw new ProtocolException("entity enter count out of range");
        }

        var list = new List<EntitySnapshot>(count);
        for (var i = 0; i < count; i++)
        {
            list.Add(EntitySnapshot.Read(r));
        }

        return new EntityEnter(list);
    }
}

/// <summary>S→C: 관심 영역에서 빠진 엔티티 id 목록(이탈 델타).</summary>
public sealed record EntityLeave(IReadOnlyList<int> EntityIds)
{
    public byte[] Encode()
    {
        var w = new PacketWriter(16 + EntityIds.Count * 4);
        w.WriteInt32(EntityIds.Count);
        foreach (var id in EntityIds)
        {
            w.WriteInt32(id);
        }

        return w.ToArray();
    }

    public static EntityLeave Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        var count = r.ReadInt32();
        if (count < 0 || count > 256)
        {
            throw new ProtocolException("entity leave count out of range");
        }

        var list = new List<int>(count);
        for (var i = 0; i < count; i++)
        {
            list.Add(r.ReadInt32());
        }

        return new EntityLeave(list);
    }
}
