namespace RedmoonM.Server;

/// <summary>Everything the host and the game core need from configuration.</summary>
public sealed class ServerOptions
{
    /// <summary>TCP bind address. 0.0.0.0 accepts LAN connections; 127.0.0.1 keeps it local-only.</summary>
    public string BindAddress { get; set; } = "0.0.0.0";

    /// <summary>Game listener port. Default 5555 (temporary agreed address for local tests).</summary>
    public int Port { get; set; } = 5555;

    /// <summary>Simulation ticks per second.</summary>
    public int TickRate { get; set; } = 20;

    /// <summary>Send a world snapshot to each player every N ticks.</summary>
    public int SnapshotEveryTicks { get; set; } = 2;

    public int MaxConnections { get; set; } = 2000;

    public int MaxCharactersPerAccount { get; set; } = 3;

    /// <summary>Test/dev convenience: logging in with an unknown account creates it.</summary>
    public bool AllowAutoRegistration { get; set; } = true;

    public int PacketsPerSecond { get; set; } = 40;

    public int ChatPerSecond { get; set; } = 3;

    /// <summary>Seconds a dropped session keeps its slot and reconnect token.</summary>
    public double ReconnectGraceSeconds { get; set; } = 45;

    public int MapWidth { get; set; } = 256;

    public int MapHeight { get; set; } = 256;

    public int ViewRadius { get; set; } = 24;

    public int MaxSnapshotEntities { get; set; } = 32;

    public string DatabasePath { get; set; } = "data/redmoon.db";

    /// <summary>Shared secret between the game host and the manager console.</summary>
    public string InternalKey { get; set; } = string.Empty;

    public string ServerName { get; set; } = "RedmoonM";

    public string Version { get; set; } = "0.1.0";

    /// <summary>Starting level a new character enters the world with.</summary>
    public int StartingHp { get; set; } = 120;

    public int StartingMp { get; set; } = 60;

    public ServerOptions Clone() => (ServerOptions)MemberwiseClone();

}
