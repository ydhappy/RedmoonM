namespace RedmoonM.Server;

/// <summary>Everything the host and the game core need from configuration.</summary>
public sealed class ServerOptions
{
    /// <summary>TCP bind address. 0.0.0.0 accepts LAN connections; 127.0.0.1 keeps it local-only.</summary>
    public string BindAddress { get; set; } = "0.0.0.0";

    /// <summary>Game listener port. Default 5555 (temporary agreed address for local tests).</summary>
    public int Port { get; set; } = 5555;

    /// <summary>Login listener port. Authenticates accounts and issues game tickets.</summary>
    public int LoginPort { get; set; } = 5554;

    /// <summary>Run the login listener in this process. Off keeps the legacy password login on 5555.</summary>
    public bool LoginServerEnabled { get; set; } = true;

    /// <summary>Address the login server tells the client to connect to (LAN IP for remote clients).</summary>
    public string PublicAddress { get; set; } = "127.0.0.1";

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
    public double ReconnectGraceSeconds { get; set; } = 30;

    /// <summary>Days a deleted character stays restorable before it is purged.</summary>
    public int CharacterDeletionGraceDays { get; set; } = 7;

    /// <summary>Days an unclaimed mail attachment survives.</summary>
    public int MailExpiryDays { get; set; } = 30;

    public int MaxInventorySlots { get; set; } = 60;

    public int MaxWarehouseSlots { get; set; } = 60;

    public int MaxMailbox { get; set; } = 50;

    public int MaxGuildMembers { get; set; } = 30;

    public int MapWidth { get; set; } = 256;

    public int MapHeight { get; set; } = 256;

    public int ViewRadius { get; set; } = 24;

    /// <summary>
    /// AOI(관심 영역) 반경, 타일 단위. 표준 SV-05: 기본 12타일 = 384px(32px 타일 기준).
    /// 설정 키는 <c>World:AoiRadius</c> 이며 없으면 이 값이 쓰인다.
    /// </summary>
    public int AoiRadius { get; set; } = 12;

    /// <summary>
    /// 파티원은 AOI 반경 밖이어도 좌표만 축약해 스냅샷에 넣는다(<c>World:AoiPartyAlways</c>).
    /// </summary>
    public bool AoiPartyAlways { get; set; } = true;

    /// <summary>
    /// 스냅샷에 싣는 관심 영역 엔티티의 상한(자기 자신 제외). <c>World:MaxSnapshotEntities</c>.
    /// 처음 채울 때의 목표 개수다.
    /// </summary>
    public int MaxSnapshotEntities { get; set; } = 32;

    /// <summary>
    /// 상한 히스테리시스의 하한 워터마크 — 이미 실린 엔티티가 이 수 아래로 줄어야 새 엔티티를 받는다.
    /// 0 이면 히스테리시스 없이 <see cref="MaxSnapshotEntities"/> 하드 컷(경계에서 깜빡임).
    /// 기본 28 = 32 의 87.5%. <c>World:AoiRefillThreshold</c>.
    /// </summary>
    public int AoiRefillThreshold { get; set; } = 28;

    /// <summary>Party experience is shared with members within this many tiles.</summary>
    public int PartyShareRadius { get; set; } = 12;

    /// <summary>Seconds the player stays dead before auto-respawn (Can also press Respawn).</summary>
    public int AutoRespawnSeconds { get; set; } = 5;

    /// <summary>Safe zone radius around the map centre where PK is refused.</summary>
    public int SafeZoneRadius { get; set; } = 10;

    /// <summary>Honor lost when killing an innocent player (design value).</summary>
    public int PkHonorPenalty { get; set; } = 30;

    /// <summary>Honor gained when killing an evil player (design value).</summary>
    public int PkHonorReward { get; set; } = 15;

    public string DatabasePath { get; set; } = "data/redmoon.db";

    /// <summary>Where //reload reads items.json / skills.json from (relative to the host's content root).</summary>
    public string SeedDirectory { get; set; } = "seed";

    /// <summary>
    /// Which seed profile to boot with: "legacy"(기본, seed/*.json 0.2.0 데이터) 또는
    /// "mvp"(seed/mvp/*.json — docs/13 MVP 슬라이스 4직업·10아이템·5몬스터·3NPC·12스킬·맵 1).
    /// </summary>
    public string SeedProfile { get; set; } = "legacy";

    /// <summary>
    /// Development bootstrap: these account names are promoted to ADMIN on login so an operator can
    /// use // commands before any manager change. Empty in a real deployment.
    /// </summary>
    public string[] GmAccountNames { get; set; } = Array.Empty<string>();

    /// <summary>Shared secret between the game host and the manager console.</summary>
    public string InternalKey { get; set; } = string.Empty;

    public string ServerName { get; set; } = "RedmoonM";

    public string Version { get; set; } = "0.2.0";

    /// <summary>Gold a newly created character starts with (0 in production; the scenario run raises it).</summary>
    public long StartingGold { get; set; }

    /// <summary>Gold needed to found a guild (design value).</summary>
    public long GuildCreationCost { get; set; } = 10_000;

    /// <summary>Starting level a new character enters the world with.</summary>
    public int StartingHp { get; set; } = 120;

    public int StartingMp { get; set; } = 60;

    public ServerOptions Clone() => (ServerOptions)MemberwiseClone();
}
