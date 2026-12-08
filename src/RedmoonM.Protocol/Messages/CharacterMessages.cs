namespace RedmoonM.Protocol.Messages;

/// <summary>C→S: ask for a character to be removed. The row is kept for the grace period.</summary>
public sealed record DeleteCharacterRequest(long CharacterId)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteInt64(CharacterId);
        return w.ToArray();
    }

    public static DeleteCharacterRequest Parse(ReadOnlySpan<byte> body) => new(new PacketReader(body).ReadInt64());
}

/// <summary>C→S: cancel a pending deletion.</summary>
public sealed record RestoreCharacterRequest(long CharacterId)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteInt64(CharacterId);
        return w.ToArray();
    }

    public static RestoreCharacterRequest Parse(ReadOnlySpan<byte> body) => new(new PacketReader(body).ReadInt64());
}

/// <summary>S→C: outcome of a character operation (delete, restore).</summary>
public sealed record CharacterOpResult(bool Success, ErrorCode Code, string Message)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteBool(Success);
        w.WriteUInt16((ushort)Code);
        w.WriteString(Message);
        return w.ToArray();
    }

    public static CharacterOpResult Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new CharacterOpResult(r.ReadBool(), (ErrorCode)r.ReadUInt16(), r.ReadString());
    }
}

/// <summary>Stat keys used by <see cref="AllocateStatRequest"/>.</summary>
public static class StatKeys
{
    public const byte Str = 0;
    public const byte Spr = 1;
    public const byte Dex = 2;
    public const byte Pow = 3;
}

/// <summary>C→S: spend bonus stat points on one primary stat.</summary>
public sealed record AllocateStatRequest(byte Stat, int Points)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteByte(Stat);
        w.WriteInt32(Points);
        return w.ToArray();
    }

    public static AllocateStatRequest Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new AllocateStatRequest(r.ReadByte(), r.ReadInt32());
    }
}

/// <summary>S→C: the character's derived combat values after allocation, equipment or level changes.</summary>
public sealed record StatUpdate(
    int Str,
    int Spr,
    int Dex,
    int Pow,
    int StatPoints,
    int Honor,
    int AttackPhysical,
    int AttackMagic,
    int Defense,
    int Accuracy,
    int Evasion,
    int Hp,
    int MaxHp,
    int Mp,
    int MaxMp)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteInt32(Str);
        w.WriteInt32(Spr);
        w.WriteInt32(Dex);
        w.WriteInt32(Pow);
        w.WriteInt32(StatPoints);
        w.WriteInt32(Honor);
        w.WriteInt32(AttackPhysical);
        w.WriteInt32(AttackMagic);
        w.WriteInt32(Defense);
        w.WriteInt32(Accuracy);
        w.WriteInt32(Evasion);
        w.WriteInt32(Hp);
        w.WriteInt32(MaxHp);
        w.WriteInt32(Mp);
        w.WriteInt32(MaxMp);
        return w.ToArray();
    }

    public static StatUpdate Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new StatUpdate(
            r.ReadInt32(), r.ReadInt32(), r.ReadInt32(), r.ReadInt32(), r.ReadInt32(), r.ReadInt32(),
            r.ReadInt32(), r.ReadInt32(), r.ReadInt32(), r.ReadInt32(), r.ReadInt32(),
            r.ReadInt32(), r.ReadInt32(), r.ReadInt32(), r.ReadInt32());
    }
}
