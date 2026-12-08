namespace RedmoonM.Protocol.Messages;

/// <summary>C→S Login. ResumeToken is optional and lets a reconnecting client keep its session.</summary>
public sealed record LoginRequest(string Account, string Password, string ResumeToken)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteString(Account);
        w.WriteString(Password);
        w.WriteString(ResumeToken);
        return w.ToArray();
    }

    public static LoginRequest Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new LoginRequest(r.ReadString(), r.ReadString(), r.ReadString());
    }
}

/// <summary>S→C LoginResult.</summary>
public sealed record LoginResult(
    bool Success,
    ErrorCode Code,
    string Message,
    string SessionToken,
    string AccountName,
    int CharacterCount,
    bool AccountCreated)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteBool(Success);
        w.WriteUInt16((ushort)Code);
        w.WriteString(Message);
        w.WriteString(SessionToken);
        w.WriteString(AccountName);
        w.WriteInt32(CharacterCount);
        w.WriteBool(AccountCreated);
        return w.ToArray();
    }

    public static LoginResult Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new LoginResult(
            r.ReadBool(),
            (ErrorCode)r.ReadUInt16(),
            r.ReadString(),
            r.ReadString(),
            r.ReadString(),
            r.ReadInt32(),
            r.ReadBool());
    }
}

/// <summary>C→S CreateCharacter.</summary>
public sealed record CreateCharacterRequest(string Name, byte Class)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteString(Name);
        w.WriteByte(Class);
        return w.ToArray();
    }

    public static CreateCharacterRequest Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new CreateCharacterRequest(r.ReadString(), r.ReadByte());
    }
}

public sealed record CharacterSummary(
    long Id,
    string Name,
    byte Class,
    int Level,
    int Exp,
    int Hp,
    int MaxHp,
    long Gold,
    int MapId,
    string Guild)
{
    public void Write(PacketWriter w)
    {
        w.WriteInt64(Id);
        w.WriteString(Name);
        w.WriteByte(Class);
        w.WriteInt32(Level);
        w.WriteInt32(Exp);
        w.WriteInt32(Hp);
        w.WriteInt32(MaxHp);
        w.WriteInt64(Gold);
        w.WriteInt32(MapId);
        w.WriteString(Guild);
    }

    public static CharacterSummary Read(PacketReader r) => new(
        r.ReadInt64(),
        r.ReadString(),
        r.ReadByte(),
        r.ReadInt32(),
        r.ReadInt32(),
        r.ReadInt32(),
        r.ReadInt32(),
        r.ReadInt64(),
        r.ReadInt32(),
        r.ReadString());
}

/// <summary>S→C CharacterList, also used as the reply to a successful character creation.</summary>
public sealed record CharacterListResponse(IReadOnlyList<CharacterSummary> Characters, string Notice, ErrorCode Code)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteUInt16((ushort)Code);
        w.WriteString(Notice);
        w.WriteInt32(Characters.Count);
        foreach (var c in Characters)
        {
            c.Write(w);
        }

        return w.ToArray();
    }

    public static CharacterListResponse Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        var code = (ErrorCode)r.ReadUInt16();
        var notice = r.ReadString();
        var count = r.ReadInt32();
        if (count < 0 || count > 64)
        {
            throw new ProtocolException("character list size out of range");
        }

        var list = new List<CharacterSummary>(count);
        for (var i = 0; i < count; i++)
        {
            list.Add(CharacterSummary.Read(r));
        }

        return new CharacterListResponse(list, notice, code);
    }
}

/// <summary>C→S EnterWorld.</summary>
public sealed record EnterWorldRequest(long CharacterId, int Channel)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteInt64(CharacterId);
        w.WriteInt32(Channel);
        return w.ToArray();
    }

    public static EnterWorldRequest Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new EnterWorldRequest(r.ReadInt64(), r.ReadInt32());
    }
}

/// <summary>S→C EnterWorldResult.</summary>
public sealed record EnterWorldResult(
    bool Success,
    ErrorCode Code,
    string Message,
    int EntityId,
    long CharacterId,
    string CharacterName,
    byte Class,
    int Level,
    int Exp,
    int Hp,
    int MaxHp,
    int Mp,
    int MaxMp,
    long Gold,
    int MapId,
    int Channel,
    int X,
    int Y)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteBool(Success);
        w.WriteUInt16((ushort)Code);
        w.WriteString(Message);
        w.WriteInt32(EntityId);
        w.WriteInt64(CharacterId);
        w.WriteString(CharacterName);
        w.WriteByte(Class);
        w.WriteInt32(Level);
        w.WriteInt32(Exp);
        w.WriteInt32(Hp);
        w.WriteInt32(MaxHp);
        w.WriteInt32(Mp);
        w.WriteInt32(MaxMp);
        w.WriteInt64(Gold);
        w.WriteInt32(MapId);
        w.WriteInt32(Channel);
        w.WriteInt32(X);
        w.WriteInt32(Y);
        return w.ToArray();
    }

    public static EnterWorldResult Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new EnterWorldResult(
            r.ReadBool(),
            (ErrorCode)r.ReadUInt16(),
            r.ReadString(),
            r.ReadInt32(),
            r.ReadInt64(),
            r.ReadString(),
            r.ReadByte(),
            r.ReadInt32(),
            r.ReadInt32(),
            r.ReadInt32(),
            r.ReadInt32(),
            r.ReadInt32(),
            r.ReadInt32(),
            r.ReadInt64(),
            r.ReadInt32(),
            r.ReadInt32(),
            r.ReadInt32(),
            r.ReadInt32());
    }
}

/// <summary>C→S Move to an absolute tile inside the current map.</summary>
public sealed record MoveRequest(int X, int Y, ushort Sequence)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteInt32(X);
        w.WriteInt32(Y);
        w.WriteUInt16(Sequence);
        return w.ToArray();
    }

    public static MoveRequest Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new MoveRequest(r.ReadInt32(), r.ReadInt32(), r.ReadUInt16());
    }
}

/// <summary>C→S Attack a nearby entity.</summary>
public sealed record AttackRequest(int TargetEntityId, ushort Sequence)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteInt32(TargetEntityId);
        w.WriteUInt16(Sequence);
        return w.ToArray();
    }

    public static AttackRequest Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new AttackRequest(r.ReadInt32(), r.ReadUInt16());
    }
}

/// <summary>C→S Chat. Scope 0 = local, 1 = channel.</summary>
public sealed record ChatRequest(string Text, byte Scope)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteString(Text);
        w.WriteByte(Scope);
        return w.ToArray();
    }

    public static ChatRequest Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new ChatRequest(r.ReadString(), r.ReadByte());
    }
}

/// <summary>C→S Ping, echoing a client clock value for round-trip measurement.</summary>
public sealed record PingRequest(long ClientTimeMs)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteInt64(ClientTimeMs);
        return w.ToArray();
    }

    public static PingRequest Parse(ReadOnlySpan<byte> body) => new(new PacketReader(body).ReadInt64());
}

/// <summary>S→C Pong.</summary>
public sealed record PongResponse(long ClientTimeMs, long ServerTimeMs, int OnlinePlayers)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteInt64(ClientTimeMs);
        w.WriteInt64(ServerTimeMs);
        w.WriteInt32(OnlinePlayers);
        return w.ToArray();
    }

    public static PongResponse Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new PongResponse(r.ReadInt64(), r.ReadInt64(), r.ReadInt32());
    }
}

/// <summary>One entity as seen inside a snapshot.</summary>
public sealed record EntitySnapshot(
    int EntityId,
    byte Kind,
    string Name,
    int X,
    int Y,
    int Hp,
    int MaxHp,
    int Level)
{
    public const byte KindPlayer = 0;
    public const byte KindMonster = 1;

    public void Write(PacketWriter w)
    {
        w.WriteInt32(EntityId);
        w.WriteByte(Kind);
        w.WriteString(Name);
        w.WriteInt32(X);
        w.WriteInt32(Y);
        w.WriteInt32(Hp);
        w.WriteInt32(MaxHp);
        w.WriteInt32(Level);
    }

    public static EntitySnapshot Read(PacketReader r) => new(
        r.ReadInt32(),
        r.ReadByte(),
        r.ReadString(),
        r.ReadInt32(),
        r.ReadInt32(),
        r.ReadInt32(),
        r.ReadInt32(),
        r.ReadInt32());
}

/// <summary>S→C WorldSnapshot: the sender's own state plus nearby entities and recent events.</summary>
public sealed record WorldSnapshot(
    int Tick,
    long ServerTimeMs,
    int SelfEntityId,
    int Hp,
    int MaxHp,
    int Mp,
    int MaxMp,
    int Exp,
    int Level,
    long Gold,
    int X,
    int Y,
    int MapId,
    int Channel,
    int OnlineInChannel,
    IReadOnlyList<EntitySnapshot> Entities,
    IReadOnlyList<string> Events)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteInt32(Tick);
        w.WriteInt64(ServerTimeMs);
        w.WriteInt32(SelfEntityId);
        w.WriteInt32(Hp);
        w.WriteInt32(MaxHp);
        w.WriteInt32(Mp);
        w.WriteInt32(MaxMp);
        w.WriteInt32(Exp);
        w.WriteInt32(Level);
        w.WriteInt64(Gold);
        w.WriteInt32(X);
        w.WriteInt32(Y);
        w.WriteInt32(MapId);
        w.WriteInt32(Channel);
        w.WriteInt32(OnlineInChannel);
        w.WriteInt32(Entities.Count);
        foreach (var e in Entities)
        {
            e.Write(w);
        }

        w.WriteInt32(Events.Count);
        foreach (var e in Events)
        {
            w.WriteString(e);
        }

        return w.ToArray();
    }

    public static WorldSnapshot Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        var tick = r.ReadInt32();
        var serverTime = r.ReadInt64();
        var selfId = r.ReadInt32();
        var hp = r.ReadInt32();
        var maxHp = r.ReadInt32();
        var mp = r.ReadInt32();
        var maxMp = r.ReadInt32();
        var exp = r.ReadInt32();
        var level = r.ReadInt32();
        var gold = r.ReadInt64();
        var x = r.ReadInt32();
        var y = r.ReadInt32();
        var mapId = r.ReadInt32();
        var channel = r.ReadInt32();
        var online = r.ReadInt32();
        var entityCount = r.ReadInt32();
        if (entityCount < 0 || entityCount > 256)
        {
            throw new ProtocolException("entity count out of range");
        }

        var entities = new List<EntitySnapshot>(entityCount);
        for (var i = 0; i < entityCount; i++)
        {
            entities.Add(EntitySnapshot.Read(r));
        }

        var eventCount = r.ReadInt32();
        if (eventCount < 0 || eventCount > 64)
        {
            throw new ProtocolException("event count out of range");
        }

        var events = new List<string>(eventCount);
        for (var i = 0; i < eventCount; i++)
        {
            events.Add(r.ReadString());
        }

        return new WorldSnapshot(tick, serverTime, selfId, hp, maxHp, mp, maxMp, exp, level, gold,
            x, y, mapId, channel, online, entities, events);
    }
}

/// <summary>S→C ChatBroadcast. Scope 0 = local, 1 = channel, 2 = system/announcement.</summary>
public sealed record ChatBroadcast(byte Scope, string From, string Text, long ServerTimeMs)
{
    public const byte ScopeLocal = 0;
    public const byte ScopeChannel = 1;
    public const byte ScopeSystem = 2;

    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteByte(Scope);
        w.WriteString(From);
        w.WriteString(Text);
        w.WriteInt64(ServerTimeMs);
        return w.ToArray();
    }

    public static ChatBroadcast Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new ChatBroadcast(r.ReadByte(), r.ReadString(), r.ReadString(), r.ReadInt64());
    }
}

/// <summary>S→C ErrorResult.</summary>
public sealed record ErrorResult(ErrorCode Code, string Message, Opcode RelatedOpcode)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteUInt16((ushort)Code);
        w.WriteString(Message);
        w.WriteUInt16((ushort)RelatedOpcode);
        return w.ToArray();
    }

    public static ErrorResult Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new ErrorResult((ErrorCode)r.ReadUInt16(), r.ReadString(), (Opcode)r.ReadUInt16());
    }
}
