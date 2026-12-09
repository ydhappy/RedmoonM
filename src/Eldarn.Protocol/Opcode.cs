namespace Eldarn.Protocol;

/// <summary>
/// Message identifiers. Client to server values are 1..99, server to client 101..199.
/// The login server (5554) and the game server (5555) share the frame format; opcodes 70..79
/// stay reserved for the login server. Values are grouped by area, not by adjacency: when an
/// area runs out of numbers a new one is taken from the free space and noted in the canonical doc.
/// </summary>
public enum Opcode : ushort
{
    None = 0,

    // ------------------------------------------------------------ client -> game server
    Login = 1,
    CreateCharacter = 2,
    EnterWorld = 3,
    Move = 4,
    Attack = 5,
    Chat = 6,
    Ping = 7,

    DeleteCharacter = 8,
    RestoreCharacter = 9,
    AllocateStat = 10,

    InventoryList = 11,
    EquipItem = 12,
    UnequipItem = 13,
    UseItem = 14,
    EnhanceItem = 15,
    RefineItem = 16,
    WarehouseList = 17,
    WarehouseDeposit = 18,
    WarehouseWithdraw = 19,

    SkillList = 20,
    SkillLearn = 21,
    SkillCast = 22,

    PartyCreate = 23,
    PartyInvite = 24,
    PartyRespond = 25,
    PartyLeave = 26,
    PartyKick = 27,

    /// <summary>파티 설정 변경 `{string lootRule, int32 shareRadius}` — 파티장만(§7.12).</summary>
    PartySettings = 80,

    GuildCreate = 28,
    GuildInvite = 29,
    GuildRespond = 30,
    GuildLeave = 31,
    GuildInfoRequest = 32,
    GuildKick = 33,
    GuildSetRank = 34,
    GuildDeposit = 35,
    GuildWithdraw = 36,

    MailList = 37,
    MailRead = 38,
    MailClaim = 39,
    MailSend = 40,
    MailDelete = 41,

    TradeRequest = 42,
    TradeRespond = 43,
    TradeOfferRequest = 44,
    TradeConfirm = 45,
    TradeCancel = 46,

    ShopList = 47,
    ShopBuy = 48,
    ShopSell = 49,
    NpcTalk = 50,

    QuestList = 51,
    QuestAccept = 52,
    QuestComplete = 53,
    AttendanceClaim = 54,
    RankingRequest = 55,

    BlockList = 56,
    BlockAdd = 57,
    BlockRemove = 58,

    BuffList = 59,
    Respawn = 60,
    GmCommand = 61,

    /// <summary>Game-server login using a one-time ticket issued by the login server.</summary>
    TicketLogin = 62,

    /// <summary>Move to a connected map (seed maps.json connections).</summary>
    ChangeMap = 63,

    // ------------------------------------------------------------ MVP 슬라이스 (docs/13 §4)
    /// <summary>interact{npcId} — NPC 대화(상점·퀘스트·잡담).</summary>
    MvpInteract = 64,

    /// <summary>shopBuy{itemId,count} — NPC 상점 구매.</summary>
    MvpShopBuy = 65,

    /// <summary>shopSell{slot,count} — 소지품 판매.</summary>
    MvpShopSell = 66,

    /// <summary>inventory{} — 소지품·골드 조회.</summary>
    MvpInventory = 67,

    /// <summary>useSkill{skillId,targetId} — 스킬 사용.</summary>
    MvpUseSkill = 68,

    /// <summary>questAccept{questId} — 퀘스트 수락.</summary>
    MvpQuestAccept = 69,

    // ------------------------------------------------------------ client -> login server
    AuthLogin = 70,
    AuthSelectServer = 71,

    // ------------------------------------------------------------ server -> client
    LoginResult = 101,
    CharacterList = 102,
    EnterWorldResult = 103,
    WorldSnapshot = 104,
    ChatBroadcast = 105,
    ErrorResult = 106,
    Pong = 107,

    CharacterOpResult = 110,
    InventoryListResult = 111,
    InventoryUpdate = 112,
    EquipResult = 113,
    EnhanceResult = 114,
    WarehouseListResult = 115,
    WarehouseResult = 116,

    SkillListResult = 117,
    SkillLearnResult = 118,
    SkillCastResult = 119,
    EffectsUpdate = 120,

    PartyInfo = 121,
    PartyInviteNotice = 122,
    PartyResult = 123,
    GuildInfo = 124,
    GuildResult = 125,
    GuildInviteNotice = 126,

    MailListResult = 127,
    MailResult = 128,
    TradeState = 129,
    TradeOffer = 130,
    TradeResult = 131,

    ShopListResult = 132,
    ShopResult = 133,
    NpcDialog = 134,
    QuestListResult = 135,
    QuestResult = 136,
    AttendanceResult = 137,
    RankingList = 138,
    BlockListResult = 139,

    CombatEvent = 140,
    DeathNotice = 141,
    StatUpdate = 142,
    ChatDelivered = 143,
    TradeInviteNotice = 144,
    MapChangeResult = 145,

    // ------------------------------------------------------------ MVP 슬라이스 (docs/13 §4)
    /// <summary>npcDialog{npcId,kind,text,options[]}</summary>
    MvpNpcDialog = 146,

    /// <summary>shopList{items[]}</summary>
    MvpShopList = 147,

    /// <summary>inventory{items[],gold}</summary>
    MvpInventoryResult = 148,

    /// <summary>effect{skillId,x,y,targets[]}</summary>
    MvpEffect = 149,

    AuthLoginResult = 150,
    AuthServerList = 151,

    /// <summary>questUpdate{questId,progress,goal,state}</summary>
    MvpQuestUpdate = 152,

    /// <summary>AOI 진입 델타: 관심 영역에 들어온 엔티티 목록(SV-05).</summary>
    EntityEnter = 153,

    /// <summary>AOI 이탈 델타: 관심 영역에서 빠진 엔티티 id 목록(SV-05).</summary>
    EntityLeave = 154,

    /// <summary>우편 본문(`MailContent`) — `MailRead(38)` 응답으로 `MailResult(128)` 뒤에 이어진다.</summary>
    MailContent = 155,
}

/// <summary>How a frame violated the protocol.</summary>
public enum FrameError
{
    None = 0,
    Incomplete = 1,
    TooSmall = 2,
    TooLarge = 3,
    VersionMismatch = 4,
    UnknownOpcode = 5,
}

/// <summary>Result codes carried by <see cref="Messages.ErrorResult"/> and the login/enter replies.</summary>
public enum ErrorCode : ushort
{
    None = 0,
    BadRequest = 1,
    InvalidCredentials = 2,
    AccountBanned = 3,
    AccountNotFound = 4,
    CharacterNotFound = 5,
    DuplicateCharacterName = 6,
    InvalidCharacterName = 7,
    NotInWorld = 8,
    RateLimited = 9,
    ServerFull = 10,
    UnsupportedVersion = 11,
    InternalError = 12,
    SessionExpired = 13,
    TargetNotFound = 14,
    AlreadyInWorld = 15,
    CharacterLimitReached = 16,
    NotImplemented = 17,

    // ------------------------------------------------------------ 0.2.0 additions
    NotEnoughGold = 18,
    NotEnoughMp = 19,
    NotEnoughItem = 20,
    InventoryFull = 21,
    ItemNotFound = 22,
    ItemNotUsable = 23,
    SlotOccupied = 24,
    RequirementNotMet = 25,
    OnCooldown = 26,
    NotEnoughSpirit = 27,
    HonorRestricted = 28,
    AlreadyLearned = 29,
    PartyFull = 30,
    PartyNotFound = 31,
    NotPartyLeader = 32,
    GuildNotFound = 33,
    DuplicateGuildName = 34,
    GuildFull = 35,
    NotGuildMaster = 36,
    GuildPermissionDenied = 37,
    AlreadyInGuild = 38,
    NotInGuild = 39,
    TradeBusy = 40,
    TradeNotOpen = 41,
    TradeNotConfirmed = 42,
    MailNotFound = 43,
    MailAlreadyClaimed = 44,
    MailExpired = 45,
    MailboxFull = 46,
    ShopNotFound = 47,
    CannotSell = 48,
    TargetBlocked = 49,
    WrongChannel = 50,
    CharacterDeleted = 51,
    Dead = 52,
    GmOnly = 53,
    QuestNotFound = 54,
    QuestAlreadyActive = 55,
    QuestNotComplete = 56,
    QuestNotActive = 57,
    AttendanceAlreadyClaimed = 58,
    TicketInvalid = 59,
    TicketExpired = 60,
    DuplicateLogin = 61,
    NotEnoughStatPoints = 62,
    Maintenance = 63,

    /// <summary>MVP E20: 이 직업이 쓸 수 없는 아이템/스킬.</summary>
    ClassMismatch = 64,
}

public static class ErrorCodeText
{
    public static string Describe(ErrorCode code) => code switch
    {
        ErrorCode.None => "ok",
        ErrorCode.BadRequest => "잘못된 요청입니다",
        ErrorCode.InvalidCredentials => "아이디 또는 비밀번호가 올바르지 않습니다",
        ErrorCode.AccountBanned => "이용이 제한된 계정입니다",
        ErrorCode.AccountNotFound => "계정을 찾을 수 없습니다",
        ErrorCode.CharacterNotFound => "캐릭터를 찾을 수 없습니다",
        ErrorCode.DuplicateCharacterName => "이미 사용 중인 캐릭터 이름입니다",
        ErrorCode.InvalidCharacterName => "사용할 수 없는 캐릭터 이름입니다",
        ErrorCode.NotInWorld => "월드에 진입한 상태가 아닙니다",
        ErrorCode.RateLimited => "요청이 너무 많습니다",
        ErrorCode.ServerFull => "서버 정원이 가득 찼습니다",
        ErrorCode.UnsupportedVersion => "지원하지 않는 프로토콜 버전입니다",
        ErrorCode.InternalError => "서버 내부 오류입니다",
        ErrorCode.SessionExpired => "세션이 만료되었습니다",
        ErrorCode.TargetNotFound => "대상을 찾을 수 없습니다",
        ErrorCode.AlreadyInWorld => "이미 월드에 진입했습니다",
        ErrorCode.CharacterLimitReached => "캐릭터를 더 만들 수 없습니다",
        ErrorCode.NotImplemented => "아직 지원하지 않는 기능입니다",
        ErrorCode.NotEnoughGold => "골드가 부족합니다",
        ErrorCode.NotEnoughMp => "마나가 부족합니다",
        ErrorCode.NotEnoughItem => "아이템이 부족합니다",
        ErrorCode.InventoryFull => "소지품 칸이 가득 찼습니다",
        ErrorCode.ItemNotFound => "아이템을 찾을 수 없습니다",
        ErrorCode.ItemNotUsable => "사용할 수 없는 아이템입니다",
        ErrorCode.SlotOccupied => "이미 해당 부위에 장비가 있습니다",
        ErrorCode.RequirementNotMet => "착용 조건을 만족하지 못합니다",
        ErrorCode.OnCooldown => "아직 재사용 대기 중입니다",
        ErrorCode.NotEnoughSpirit => "정신 수치가 부족합니다",
        ErrorCode.HonorRestricted => "명성 조건을 만족하지 못합니다",
        ErrorCode.AlreadyLearned => "이미 습득한 스킬입니다",
        ErrorCode.PartyFull => "파티 정원이 가득 찼습니다",
        ErrorCode.PartyNotFound => "파티를 찾을 수 없습니다",
        ErrorCode.NotPartyLeader => "파티장만 할 수 있습니다",
        ErrorCode.GuildNotFound => "길드를 찾을 수 없습니다",
        ErrorCode.DuplicateGuildName => "이미 같은 이름의 길드가 있습니다",
        ErrorCode.GuildFull => "길드 정원이 가득 찼습니다",
        ErrorCode.NotGuildMaster => "길드장만 할 수 있습니다",
        ErrorCode.GuildPermissionDenied => "길드 직위 권한이 부족합니다",
        ErrorCode.AlreadyInGuild => "이미 길드에 소속되어 있습니다",
        ErrorCode.NotInGuild => "길드에 소속되어 있지 않습니다",
        ErrorCode.TradeBusy => "이미 거래 중입니다",
        ErrorCode.TradeNotOpen => "진행 중인 거래가 없습니다",
        ErrorCode.TradeNotConfirmed => "양쪽 확인이 끝나지 않았습니다",
        ErrorCode.MailNotFound => "우편을 찾을 수 없습니다",
        ErrorCode.MailAlreadyClaimed => "이미 수령한 우편입니다",
        ErrorCode.MailExpired => "만료된 우편입니다",
        ErrorCode.MailboxFull => "우편함이 가득 찼습니다",
        ErrorCode.ShopNotFound => "상점을 찾을 수 없습니다",
        ErrorCode.CannotSell => "판매할 수 없는 아이템입니다",
        ErrorCode.TargetBlocked => "차단한 상대입니다",
        ErrorCode.WrongChannel => "다른 채널/지역입니다",
        ErrorCode.CharacterDeleted => "삭제 대기 중인 캐릭터입니다",
        ErrorCode.Dead => "캐릭터가 쓰러진 상태입니다",
        ErrorCode.GmOnly => "운영자 전용 명령입니다",
        ErrorCode.QuestNotFound => "퀘스트를 찾을 수 없습니다",
        ErrorCode.QuestAlreadyActive => "이미 진행 중인 퀘스트입니다",
        ErrorCode.QuestNotComplete => "퀘스트 목표를 아직 달성하지 못했습니다",
        ErrorCode.QuestNotActive => "진행 중인 퀘스트가 아닙니다",
        ErrorCode.AttendanceAlreadyClaimed => "오늘 출석은 이미 받았습니다",
        ErrorCode.TicketInvalid => "접속 티켓이 올바르지 않습니다",
        ErrorCode.TicketExpired => "접속 티켓이 만료되었습니다. 다시 로그인해 주세요",
        ErrorCode.DuplicateLogin => "다른 곳에서 접속 중입니다",
        ErrorCode.NotEnoughStatPoints => "남은 포인트가 부족합니다",
        ErrorCode.Maintenance => "서버 점검 중입니다. 잠시 후 다시 시도해 주세요",
        ErrorCode.ClassMismatch => "이 직업은 사용할 수 없습니다",
        _ => "알 수 없는 오류입니다",
    };
}
