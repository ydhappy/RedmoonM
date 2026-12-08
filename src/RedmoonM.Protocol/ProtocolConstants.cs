namespace RedmoonM.Protocol;

/// <summary>Wire-level constants shared by server, client simulator and tests.</summary>
public static class ProtocolConstants
{
    /// <summary>Protocol version carried in every frame header.</summary>
    public const byte Version = 1;

    /// <summary>Bytes of the length prefix (uint32, little endian).</summary>
    public const int LengthPrefixSize = 4;

    /// <summary>Bytes of version(1) + opcode(2) inside the payload.</summary>
    public const int HeaderSize = 3;

    /// <summary>Largest payload (version + opcode + body) accepted, in bytes.</summary>
    public const int MaxPayloadSize = 4 * 1024;

    /// <summary>Largest frame on the wire: length prefix + payload.</summary>
    public const int MaxFrameSize = LengthPrefixSize + MaxPayloadSize;

    /// <summary>Smallest payload that still carries a header.</summary>
    public const int MinPayloadSize = HeaderSize;

    /// <summary>Longest text accepted in a single string field.</summary>
    public const int MaxStringLength = 512;
}
