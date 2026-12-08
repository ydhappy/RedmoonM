namespace RedmoonM.Protocol.Messages;

/// <summary>Chat layers. Values 0..2 keep the 0.1.0 meaning.</summary>
public static class ChatScopes
{
    public const byte Local = 0;
    public const byte Channel = 1;
    public const byte System = 2;
    public const byte Party = 3;
    public const byte Guild = 4;
    public const byte Whisper = 5;
    public const byte Trade = 6;

    public static string Name(byte scope) => scope switch
    {
        Local => "근거리",
        Channel => "채널",
        System => "시스템",
        Party => "파티",
        Guild => "길드",
        Whisper => "귓속말",
        Trade => "거래",
        _ => "채팅",
    };
}

/// <summary>
/// C→S chat with the 0.2.0 target field. The old two-field body still parses (target stays empty).
/// </summary>
public sealed record ChatRequestEx(string Text, byte Scope, string Target)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteString(Text);
        w.WriteByte(Scope);
        w.WriteString(Target);
        return w.ToArray();
    }

    public static ChatRequestEx Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        var text = r.ReadString();
        var scope = r.ReadByte();
        var target = r.Remaining >= 2 ? r.ReadString() : string.Empty;
        return new ChatRequestEx(text, scope, target);
    }
}

/// <summary>S→C: a chat line with an explicit recipient for whispers.</summary>
public sealed record ChatDelivered(byte Scope, string From, string To, string Text, long ServerTimeMs)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteByte(Scope);
        w.WriteString(From);
        w.WriteString(To);
        w.WriteString(Text);
        w.WriteInt64(ServerTimeMs);
        return w.ToArray();
    }

    public static ChatDelivered Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new ChatDelivered(r.ReadByte(), r.ReadString(), r.ReadString(), r.ReadString(), r.ReadInt64());
    }
}

// ------------------------------------------------------------------ party

public sealed record PartyMemberInfo(int EntityId, long CharacterId, string Name, int Level, int Hp, int MaxHp)
{
    public void Write(PacketWriter w)
    {
        w.WriteInt32(EntityId);
        w.WriteInt64(CharacterId);
        w.WriteString(Name);
        w.WriteInt32(Level);
        w.WriteInt32(Hp);
        w.WriteInt32(MaxHp);
    }

    public static PartyMemberInfo Read(PacketReader r) =>
        new(r.ReadInt32(), r.ReadInt64(), r.ReadString(), r.ReadInt32(), r.ReadInt32(), r.ReadInt32());
}

/// <summary>S→C: the party the character belongs to.</summary>
public sealed record PartyInfoResponse(int PartyId, int LeaderEntityId, string LootRule, int ShareRadius, IReadOnlyList<PartyMemberInfo> Members)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteInt32(PartyId);
        w.WriteInt32(LeaderEntityId);
        w.WriteString(LootRule);
        w.WriteInt32(ShareRadius);
        w.WriteInt32(Members.Count);
        foreach (var member in Members)
        {
            member.Write(w);
        }

        return w.ToArray();
    }

    public static PartyInfoResponse Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        var partyId = r.ReadInt32();
        var leader = r.ReadInt32();
        var lootRule = r.ReadString();
        var radius = r.ReadInt32();
        var count = r.ReadInt32();
        if (count < 0 || count > 8)
        {
            throw new ProtocolException("party size out of range");
        }

        var members = new List<PartyMemberInfo>(count);
        for (var i = 0; i < count; i++)
        {
            members.Add(PartyMemberInfo.Read(r));
        }

        return new PartyInfoResponse(partyId, leader, lootRule, radius, members);
    }
}

public sealed record PartyInviteRequest(string TargetName)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteString(TargetName);
        return w.ToArray();
    }

    public static PartyInviteRequest Parse(ReadOnlySpan<byte> body) => new(new PacketReader(body).ReadString());
}

/// <summary>S→C: someone invited you. Reply with <see cref="PartyRespondRequest"/>.</summary>
public sealed record PartyInviteNotice(int PartyId, string FromName, int ExpiresInSeconds)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteInt32(PartyId);
        w.WriteString(FromName);
        w.WriteInt32(ExpiresInSeconds);
        return w.ToArray();
    }

    public static PartyInviteNotice Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new PartyInviteNotice(r.ReadInt32(), r.ReadString(), r.ReadInt32());
    }
}

public sealed record PartyRespondRequest(bool Accept)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteBool(Accept);
        return w.ToArray();
    }

    public static PartyRespondRequest Parse(ReadOnlySpan<byte> body) => new(new PacketReader(body).ReadBool());
}

/// <summary>C→S: change the loot rule or the share radius (leader only).</summary>
public sealed record PartySettingsRequest(string LootRule, int ShareRadius)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteString(LootRule);
        w.WriteInt32(ShareRadius);
        return w.ToArray();
    }

    public static PartySettingsRequest Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new PartySettingsRequest(r.ReadString(), r.ReadInt32());
    }
}

public sealed record PartyKickRequest(string Name)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteString(Name);
        return w.ToArray();
    }

    public static PartyKickRequest Parse(ReadOnlySpan<byte> body) => new(new PacketReader(body).ReadString());
}

/// <summary>S→C: outcome of a party action; <see cref="Party"/> is null when the character left.</summary>
public sealed record PartyResult(bool Success, ErrorCode Code, string Message, PartyInfoResponse? Party)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteBool(Success);
        w.WriteUInt16((ushort)Code);
        w.WriteString(Message);
        w.WriteBool(Party is not null);
        if (Party is not null)
        {
            var body = Party.Encode();
            w.WriteInt32(body.Length);
            foreach (var b in body)
            {
                w.WriteByte(b);
            }
        }

        return w.ToArray();
    }

    public static PartyResult Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        var ok = r.ReadBool();
        var code = (ErrorCode)r.ReadUInt16();
        var message = r.ReadString();
        if (!r.ReadBool())
        {
            return new PartyResult(ok, code, message, null);
        }

        var length = r.ReadInt32();
        if (length < 0 || length > 2048)
        {
            throw new ProtocolException("party payload out of range");
        }

        var buffer = new byte[length];
        for (var i = 0; i < length; i++)
        {
            buffer[i] = r.ReadByte();
        }

        return new PartyResult(ok, code, message, PartyInfoResponse.Parse(buffer));
    }
}

// ------------------------------------------------------------------ guild

public static class GuildRanks
{
    public const byte Member = 0;
    public const byte Officer = 1;
    public const byte Master = 2;

    public static string Name(byte rank) => rank switch
    {
        Master => "길드장",
        Officer => "부길드장",
        Member => "일반",
        _ => "일반",
    };
}

public sealed record GuildMemberInfo(long CharacterId, string Name, int Level, byte Rank, bool Online)
{
    public void Write(PacketWriter w)
    {
        w.WriteInt64(CharacterId);
        w.WriteString(Name);
        w.WriteInt32(Level);
        w.WriteByte(Rank);
        w.WriteBool(Online);
    }

    public static GuildMemberInfo Read(PacketReader r) =>
        new(r.ReadInt64(), r.ReadString(), r.ReadInt32(), r.ReadByte(), r.ReadBool());
}

/// <summary>S→C: guild roster and vault.</summary>
public sealed record GuildInfoResponse(
    ErrorCode Code,
    long GuildId,
    string Name,
    string MasterName,
    int Level,
    long VaultGold,
    int Mark,
    string Notice,
    IReadOnlyList<GuildMemberInfo> Members)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteUInt16((ushort)Code);
        w.WriteInt64(GuildId);
        w.WriteString(Name);
        w.WriteString(MasterName);
        w.WriteInt32(Level);
        w.WriteInt64(VaultGold);
        w.WriteInt32(Mark);
        w.WriteString(Notice);
        w.WriteInt32(Members.Count);
        foreach (var member in Members)
        {
            member.Write(w);
        }

        return w.ToArray();
    }

    public static GuildInfoResponse Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        var code = (ErrorCode)r.ReadUInt16();
        var guildId = r.ReadInt64();
        var name = r.ReadString();
        var master = r.ReadString();
        var level = r.ReadInt32();
        var vault = r.ReadInt64();
        var mark = r.ReadInt32();
        var notice = r.ReadString();
        var count = r.ReadInt32();
        if (count < 0 || count > 100)
        {
            throw new ProtocolException("guild size out of range");
        }

        var members = new List<GuildMemberInfo>(count);
        for (var i = 0; i < count; i++)
        {
            members.Add(GuildMemberInfo.Read(r));
        }

        return new GuildInfoResponse(code, guildId, name, master, level, vault, mark, notice, members);
    }
}

public sealed record GuildCreateRequest(string Name)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteString(Name);
        return w.ToArray();
    }

    public static GuildCreateRequest Parse(ReadOnlySpan<byte> body) => new(new PacketReader(body).ReadString());
}

public sealed record GuildInviteRequest(string TargetName)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteString(TargetName);
        return w.ToArray();
    }

    public static GuildInviteRequest Parse(ReadOnlySpan<byte> body) => new(new PacketReader(body).ReadString());
}

public sealed record GuildInviteNotice(string GuildName, string FromName, int ExpiresInSeconds)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteString(GuildName);
        w.WriteString(FromName);
        w.WriteInt32(ExpiresInSeconds);
        return w.ToArray();
    }

    public static GuildInviteNotice Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new GuildInviteNotice(r.ReadString(), r.ReadString(), r.ReadInt32());
    }
}

public sealed record GuildRespondRequest(bool Accept)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteBool(Accept);
        return w.ToArray();
    }

    public static GuildRespondRequest Parse(ReadOnlySpan<byte> body) => new(new PacketReader(body).ReadBool());
}

public sealed record GuildKickRequest(string Name)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteString(Name);
        return w.ToArray();
    }

    public static GuildKickRequest Parse(ReadOnlySpan<byte> body) => new(new PacketReader(body).ReadString());
}

public sealed record GuildSetRankRequest(string Name, byte Rank)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteString(Name);
        w.WriteByte(Rank);
        return w.ToArray();
    }

    public static GuildSetRankRequest Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new GuildSetRankRequest(r.ReadString(), r.ReadByte());
    }
}

/// <summary>C→S: move gold or an item stack into/out of the guild vault.</summary>
public sealed record GuildVaultRequest(long Gold, long EntryId, int Count)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteInt64(Gold);
        w.WriteInt64(EntryId);
        w.WriteInt32(Count);
        return w.ToArray();
    }

    public static GuildVaultRequest Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new GuildVaultRequest(r.ReadInt64(), r.ReadInt64(), r.ReadInt32());
    }
}

/// <summary>S→C: guild action outcome.</summary>
public sealed record GuildResult(bool Success, ErrorCode Code, string Message, long GuildId)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteBool(Success);
        w.WriteUInt16((ushort)Code);
        w.WriteString(Message);
        w.WriteInt64(GuildId);
        return w.ToArray();
    }

    public static GuildResult Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new GuildResult(r.ReadBool(), (ErrorCode)r.ReadUInt16(), r.ReadString(), r.ReadInt64());
    }
}

// ------------------------------------------------------------------ block list

public sealed record BlockListResponse(IReadOnlyList<string> Names)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteInt32(Names.Count);
        foreach (var name in Names)
        {
            w.WriteString(name);
        }

        return w.ToArray();
    }

    public static BlockListResponse Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        var count = r.ReadInt32();
        if (count < 0 || count > 200)
        {
            throw new ProtocolException("block list size out of range");
        }

        var names = new List<string>(count);
        for (var i = 0; i < count; i++)
        {
            names.Add(r.ReadString());
        }

        return new BlockListResponse(names);
    }
}

public sealed record BlockRequest(string Name)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteString(Name);
        return w.ToArray();
    }

    public static BlockRequest Parse(ReadOnlySpan<byte> body) => new(new PacketReader(body).ReadString());
}
