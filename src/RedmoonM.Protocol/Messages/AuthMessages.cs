namespace RedmoonM.Protocol.Messages;

/// <summary>
/// C→S on the login server (5554). Authenticates an account and returns a short-lived auth token.
/// The account name/password pair is the same one the game server stores.
/// </summary>
public sealed record AuthLoginRequest(string Account, string Password)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteString(Account);
        w.WriteString(Password);
        return w.ToArray();
    }

    public static AuthLoginRequest Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new AuthLoginRequest(r.ReadString(), r.ReadString());
    }
}

/// <summary>S→C from the login server. <see cref="AuthToken"/> is used once with <see cref="AuthSelectServerRequest"/>.</summary>
public sealed record AuthLoginResult(
    bool Success,
    ErrorCode Code,
    string Message,
    string AuthToken,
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
        w.WriteString(AuthToken);
        w.WriteString(AccountName);
        w.WriteInt32(CharacterCount);
        w.WriteBool(AccountCreated);
        return w.ToArray();
    }

    public static AuthLoginResult Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new AuthLoginResult(
            r.ReadBool(),
            (ErrorCode)r.ReadUInt16(),
            r.ReadString(),
            r.ReadString(),
            r.ReadString(),
            r.ReadInt32(),
            r.ReadBool());
    }
}

/// <summary>C→S login server: exchange an auth token for a one-time game-server ticket.</summary>
public sealed record AuthSelectServerRequest(string AuthToken, int ServerId)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteString(AuthToken);
        w.WriteInt32(ServerId);
        return w.ToArray();
    }

    public static AuthSelectServerRequest Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new AuthSelectServerRequest(r.ReadString(), r.ReadInt32());
    }
}

/// <summary>S→C login server: the game ticket plus the address the client should connect to.</summary>
public sealed record AuthTicketResponse(
    bool Success,
    ErrorCode Code,
    string Message,
    string Ticket,
    int ServerId,
    string ServerName,
    string Host,
    int Port,
    long ExpiresInSeconds)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteBool(Success);
        w.WriteUInt16((ushort)Code);
        w.WriteString(Message);
        w.WriteString(Ticket);
        w.WriteInt32(ServerId);
        w.WriteString(ServerName);
        w.WriteString(Host);
        w.WriteInt32(Port);
        w.WriteInt64(ExpiresInSeconds);
        return w.ToArray();
    }

    public static AuthTicketResponse Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new AuthTicketResponse(
            r.ReadBool(),
            (ErrorCode)r.ReadUInt16(),
            r.ReadString(),
            r.ReadString(),
            r.ReadInt32(),
            r.ReadString(),
            r.ReadString(),
            r.ReadInt32(),
            r.ReadInt64());
    }
}

/// <summary>
/// C→S game server: log in with the one-time ticket from the login server instead of a password.
/// </summary>
public sealed record TicketLoginRequest(string Ticket, string ResumeToken)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteString(Ticket);
        w.WriteString(ResumeToken);
        return w.ToArray();
    }

    public static TicketLoginRequest Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new TicketLoginRequest(r.ReadString(), r.ReadString());
    }
}
