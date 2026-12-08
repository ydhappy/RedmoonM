namespace RedmoonM.Protocol;

/// <summary>Message identifiers. Client to server values are 1..99, server to client 101..199.</summary>
public enum Opcode : ushort
{
    None = 0,

    // Client -> server
    Login = 1,
    CreateCharacter = 2,
    EnterWorld = 3,
    Move = 4,
    Attack = 5,
    Chat = 6,
    Ping = 7,

    // Server -> client
    LoginResult = 101,
    CharacterList = 102,
    EnterWorldResult = 103,
    WorldSnapshot = 104,
    ChatBroadcast = 105,
    ErrorResult = 106,
    Pong = 107,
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
        _ => "알 수 없는 오류입니다",
    };
}
