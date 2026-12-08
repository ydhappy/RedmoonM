namespace RedmoonM.Protocol.Messages;

// ------------------------------------------------------------------ quests

/// <summary>Quest states used by <see cref="QuestInfo"/> and the server's quest log.</summary>
public static class QuestStates
{
    public const byte Available = 0;
    public const byte Active = 1;
    public const byte Complete = 2;
}

/// <summary>One quest in the character's log (or an offerable quest when state is Available).</summary>
public sealed record QuestInfo(
    int QuestId,
    string Title,
    string Description,
    string TargetMonster,
    int Required,
    int Progress,
    byte State,
    int RewardExp,
    long RewardGold,
    int MinLevel)
{
    public void Write(PacketWriter w)
    {
        w.WriteInt32(QuestId);
        w.WriteString(Title);
        w.WriteString(Description);
        w.WriteString(TargetMonster);
        w.WriteInt32(Required);
        w.WriteInt32(Progress);
        w.WriteByte(State);
        w.WriteInt32(RewardExp);
        w.WriteInt64(RewardGold);
        w.WriteInt32(MinLevel);
    }

    public static QuestInfo Read(PacketReader r) => new(
        r.ReadInt32(),
        r.ReadString(),
        r.ReadString(),
        r.ReadString(),
        r.ReadInt32(),
        r.ReadInt32(),
        r.ReadByte(),
        r.ReadInt32(),
        r.ReadInt64(),
        r.ReadInt32());
}

public sealed record QuestListResponse(ErrorCode Code, IReadOnlyList<QuestInfo> Quests)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteUInt16((ushort)Code);
        w.WriteInt32(Quests.Count);
        foreach (var quest in Quests)
        {
            quest.Write(w);
        }

        return w.ToArray();
    }

    public static QuestListResponse Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        var code = (ErrorCode)r.ReadUInt16();
        var count = r.ReadInt32();
        if (count < 0 || count > 64)
        {
            throw new ProtocolException("quest list size out of range");
        }

        var list = new List<QuestInfo>(count);
        for (var i = 0; i < count; i++)
        {
            list.Add(QuestInfo.Read(r));
        }

        return new QuestListResponse(code, list);
    }
}

public sealed record QuestIdRequest(int QuestId)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteInt32(QuestId);
        return w.ToArray();
    }

    public static QuestIdRequest Parse(ReadOnlySpan<byte> body) => new(new PacketReader(body).ReadInt32());
}

public sealed record QuestResult(bool Success, ErrorCode Code, string Message, int QuestId, int Progress, int RewardExp, long RewardGold)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteBool(Success);
        w.WriteUInt16((ushort)Code);
        w.WriteString(Message);
        w.WriteInt32(QuestId);
        w.WriteInt32(Progress);
        w.WriteInt32(RewardExp);
        w.WriteInt64(RewardGold);
        return w.ToArray();
    }

    public static QuestResult Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new QuestResult(r.ReadBool(), (ErrorCode)r.ReadUInt16(), r.ReadString(), r.ReadInt32(), r.ReadInt32(), r.ReadInt32(), r.ReadInt64());
    }
}

// ------------------------------------------------------------------ attendance

public sealed record AttendanceResult(bool Success, ErrorCode Code, string Message, int Streak, long Gold, int ItemQuantity)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteBool(Success);
        w.WriteUInt16((ushort)Code);
        w.WriteString(Message);
        w.WriteInt32(Streak);
        w.WriteInt64(Gold);
        w.WriteInt32(ItemQuantity);
        return w.ToArray();
    }

    public static AttendanceResult Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new AttendanceResult(r.ReadBool(), (ErrorCode)r.ReadUInt16(), r.ReadString(), r.ReadInt32(), r.ReadInt64(), r.ReadInt32());
    }
}

// ------------------------------------------------------------------ rankings

public static class RankingKinds
{
    public const byte Level = 0;
    public const byte Gold = 1;
    public const byte Honor = 2;
    public const byte Pvp = 3;
}

public sealed record RankingEntry(int Rank, string Name, int Level, int Exp, long Gold, int Honor, string Guild)
{
    public void Write(PacketWriter w)
    {
        w.WriteInt32(Rank);
        w.WriteString(Name);
        w.WriteInt32(Level);
        w.WriteInt32(Exp);
        w.WriteInt64(Gold);
        w.WriteInt32(Honor);
        w.WriteString(Guild);
    }

    public static RankingEntry Read(PacketReader r) =>
        new(r.ReadInt32(), r.ReadString(), r.ReadInt32(), r.ReadInt32(), r.ReadInt64(), r.ReadInt32(), r.ReadString());
}

public sealed record RankingListResponse(byte Kind, IReadOnlyList<RankingEntry> Entries)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteByte(Kind);
        w.WriteInt32(Entries.Count);
        foreach (var entry in Entries)
        {
            entry.Write(w);
        }

        return w.ToArray();
    }

    public static RankingListResponse Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        var kind = r.ReadByte();
        var count = r.ReadInt32();
        if (count < 0 || count > 100)
        {
            throw new ProtocolException("ranking size out of range");
        }

        var list = new List<RankingEntry>(count);
        for (var i = 0; i < count; i++)
        {
            list.Add(RankingEntry.Read(r));
        }

        return new RankingListResponse(kind, list);
    }
}

public sealed record RankingRequest(byte Kind)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteByte(Kind);
        return w.ToArray();
    }

    public static RankingRequest Parse(ReadOnlySpan<byte> body) =>
        new(body.Length >= 1 ? new PacketReader(body).ReadByte() : RankingKinds.Level);
}

// ------------------------------------------------------------------ combat / death

/// <summary>S→C: one combat swing, whether from a player, a monster or a skill.</summary>
public sealed record CombatEvent(
    int AttackerEntityId,
    int TargetEntityId,
    int Damage,
    bool Critical,
    bool Killed,
    byte DamageKind,
    string SkillId,
    int TargetHpLeft)
{
    public const byte KindPhysical = 0;
    public const byte KindMagic = 1;
    public const byte KindAoe = 2;
    public const byte KindBoss = 3;

    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteInt32(AttackerEntityId);
        w.WriteInt32(TargetEntityId);
        w.WriteInt32(Damage);
        w.WriteBool(Critical);
        w.WriteBool(Killed);
        w.WriteByte(DamageKind);
        w.WriteString(SkillId);
        w.WriteInt32(TargetHpLeft);
        return w.ToArray();
    }

    public static CombatEvent Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new CombatEvent(r.ReadInt32(), r.ReadInt32(), r.ReadInt32(), r.ReadBool(), r.ReadBool(),
            r.ReadByte(), r.ReadString(), r.ReadInt32());
    }
}

/// <summary>S→C: the character died. <see cref="PenaltyExp"/> is what the death cost.</summary>
public sealed record DeathNotice(string KillerName, string Message, int PenaltyExp, int RespawnSeconds, int HonorChange)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteString(KillerName);
        w.WriteString(Message);
        w.WriteInt32(PenaltyExp);
        w.WriteInt32(RespawnSeconds);
        w.WriteInt32(HonorChange);
        return w.ToArray();
    }

    public static DeathNotice Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new DeathNotice(r.ReadString(), r.ReadString(), r.ReadInt32(), r.ReadInt32(), r.ReadInt32());
    }
}

/// <summary>C→S: GM command typed as chat text (only operator accounts may use it).</summary>
public sealed record GmCommandRequest(string Text)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteString(Text);
        return w.ToArray();
    }

    public static GmCommandRequest Parse(ReadOnlySpan<byte> body) => new(new PacketReader(body).ReadString());
}
