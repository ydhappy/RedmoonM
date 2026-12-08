namespace RedmoonM.Server.Gm;

/// <summary>
/// Access levels shared by the in-game // commands and the manager console.
/// The numeric order is the authority order: a command needs a level at or above its minimum.
/// </summary>
public static class AccessLevels
{
    public const byte User = 0;
    public const byte GM = 1;
    public const byte Admin = 2;
    public const byte Sys = 3;

    public static string Name(byte level) => level switch
    {
        >= Sys => "SYS",
        >= Admin => "ADMIN",
        >= GM => "GM",
        _ => "USER",
    };

    /// <summary>Maps a manager operator role ("admin", "GM", "sys") to a level.</summary>
    public static byte FromRole(string? role) => (role ?? string.Empty).ToUpperInvariant() switch
    {
        "SYS" => Sys,
        "ADMIN" => Admin,
        "GM" => GM,
        _ => User,
    };

    public static byte Parse(string? text) => (text ?? string.Empty).Trim().ToUpperInvariant() switch
    {
        "SYS" => Sys,
        "ADMIN" => Admin,
        "GM" => GM,
        _ => User,
    };
}

/// <summary>Server life cycle: while draining nobody new may log in; maintenance mass-kicks.</summary>
public enum ServerPhase
{
    Online = 0,
    Draining = 1,
    Maintenance = 2,
}

/// <summary>One command in the // table: syntax, required level and whether it changes data.</summary>
public sealed record GmCommandDefinition(
    string Name,
    byte MinLevel,
    string Usage,
    string Description,
    bool Writes = false,
    bool RequiresReason = false,
    bool RequiresTarget = false);

/// <summary>A parsed command line.</summary>
public sealed record GmInvocation(string Name, IReadOnlyList<string> Args, string Raw)
{
    public string Arg(int index) => index < Args.Count ? Args[index] : string.Empty;

    public int IntArg(int index) => int.TryParse(Arg(index), out var value) ? value : int.MinValue;

    public long LongArg(int index) => long.TryParse(Arg(index), out var value) ? value : long.MinValue;

    /// <summary>Everything after the given argument index, joined as the free-text reason.</summary>
    public string Tail(int fromIndex) => string.Join(' ', Args.Skip(fromIndex));
}

/// <summary>
/// The // command table: a prefix, an access level per command, a target and parameters, and a
/// mandatory reason for write commands. This is a common shape for MMORPG operations panels;
/// everything here (names, levels, messages) is this server's own design.
/// See docs/10-GM-명령.md.
/// </summary>
public static class GmCommandTable
{
    public const string Prefix = "//";

    /// <summary>Single grant limits; anything above is refused instead of silently clamped.</summary>
    public const long MaxGoldPerCommand = 1_000_000;
    public const int MaxItemsPerCommand = 999;

    public static readonly IReadOnlyList<GmCommandDefinition> All = new List<GmCommandDefinition>
    {
        // 조회
        new("who", AccessLevels.GM, "//who", "온라인 접속자 목록"),
        new("char", AccessLevels.GM, "//char <이름>", "캐릭터 상세(레벨·좌표·HP·장비 요약)", RequiresTarget: true),
        new("item", AccessLevels.GM, "//item <코드|이름>", "아이템 정의 조회"),
        new("stat", AccessLevels.GM, "//stat", "서버 상태(TPS·접속자·틱)"),

        // 이동
        new("goto", AccessLevels.GM, "//goto <이름>", "대상 위치로 이동", RequiresTarget: true),
        new("recall", AccessLevels.GM, "//recall <이름> [x y]", "대상을 내 위치(또는 좌표)로 소환", RequiresTarget: true),
        new("teleport", AccessLevels.GM, "//teleport <x> <y>", "내 위치 이동"),
        new("unstuck", AccessLevels.GM, "//unstuck <이름>", "대상을 마을 중앙으로 이동", RequiresTarget: true),

        // 지급/회수
        new("give", AccessLevels.GM, "//give <이름> <아이템> <수량> <사유>", "아이템 지급(오프라인이면 우편)", Writes: true, RequiresReason: true, RequiresTarget: true),
        new("gold", AccessLevels.GM, "//gold <이름> <액수> <사유>", "골드 지급/차감(오프라인이면 우편)", Writes: true, RequiresReason: true, RequiresTarget: true),
        new("take", AccessLevels.Admin, "//take <이름> <아이템> <수량> <사유>", "아이템 회수", Writes: true, RequiresReason: true, RequiresTarget: true),

        // 제재
        new("kick", AccessLevels.GM, "//kick <이름> [사유]", "접속 종료", Writes: true, RequiresTarget: true),
        new("ban", AccessLevels.Admin, "//ban <이름> <분> <사유>", "계정 차단(0=영구)", Writes: true, RequiresReason: true, RequiresTarget: true),
        new("unban", AccessLevels.Admin, "//unban <이름> <사유>", "계정 차단 해제", Writes: true, RequiresReason: true, RequiresTarget: true),

        // 운영
        new("announce", AccessLevels.GM, "//announce <문구>", "전체 공지", Writes: true),
        new("maintenance", AccessLevels.Admin, "//maintenance <on|off|drain>", "서버 상태 전환", Writes: true),
        new("reload", AccessLevels.Admin, "//reload <items|skills|seed|drops>", "카탈로그 재적재", Writes: true),

        // 디버그
        new("spawn", AccessLevels.GM, "//spawn <몬스터id> <수>", "몬스터 소환"),
        new("kill", AccessLevels.GM, "//kill <이름>", "대상 즉사(자기 자신 불가)", Writes: true, RequiresTarget: true),
        new("heal", AccessLevels.GM, "//heal [이름]", "HP/MP 회복"),
        new("help", AccessLevels.User, "//help [명령]", "명령 목록(권한 내)"),

        // 매니저가 내부 API로 실행할 때 쓰는 별칭
        new("phase", AccessLevels.Admin, "//phase <online|drain|maintenance>", "서버 상태 전환(별칭)"),
    };

    public static GmCommandDefinition? Find(string name) =>
        All.FirstOrDefault(c => string.Equals(c.Name, name, StringComparison.OrdinalIgnoreCase));

    /// <summary>Commands a given access level may see/run.</summary>
    public static IReadOnlyList<GmCommandDefinition> VisibleTo(byte level) =>
        All.Where(c => level >= c.MinLevel).ToList();

    /// <summary>
    /// Parses "//who" or "/who" or "who" into a command invocation. Returns null when the text is
    /// not a command line at all or carries no command name.
    /// </summary>
    public static GmInvocation? Parse(string? text)
    {
        if (string.IsNullOrWhiteSpace(text))
        {
            return null;
        }

        var raw = text.Trim();
        var body = raw.StartsWith(Prefix, StringComparison.Ordinal) ? raw[Prefix.Length..]
            : raw.StartsWith('/') ? raw[1..]
            : raw;

        var parts = body.Split(' ', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);
        if (parts.Length == 0)
        {
            return null;
        }

        return new GmInvocation(parts[0].ToLowerInvariant(), parts.Skip(1).ToArray(), raw);
    }

    /// <summary>True when the chat text is meant as a command (// or /).</summary>
    public static bool LooksLikeCommand(string? text) =>
        text is not null && (text.StartsWith(Prefix, StringComparison.Ordinal) || text.StartsWith('/'));
}
