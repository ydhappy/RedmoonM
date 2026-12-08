using System.Collections.Concurrent;
using System.Diagnostics;
using System.Text.RegularExpressions;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Logging;
using RedmoonM.Persistence;
using RedmoonM.Persistence.Entities;
using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using RedmoonM.Server.Auth;
using RedmoonM.Server.Buffs;
using RedmoonM.Server.Catalogs;
using RedmoonM.Server.Combat;
using RedmoonM.Server.Economy;
using RedmoonM.Server.Gm;
using RedmoonM.Server.Seeding;
using RedmoonM.Server.Social;
using RedmoonM.Server.Stats;
using RedmoonM.Server.World;
using RedmoonM.Server.Mvp;

namespace RedmoonM.Server;

public sealed record ChannelStatus(int Channel, int Players);

public sealed record ServerStatus(
    string ServerName,
    string Version,
    int Port,
    int LoginPort,
    string BindAddress,
    int TickRate,
    int Connections,
    int OnlinePlayers,
    double Tps,
    double TickMs,
    long TickCount,
    long TotalConnections,
    long TotalLogins,
    long TotalErrors,
    long UptimeSeconds,
    DateTimeOffset StartedAtUtc,
    IReadOnlyList<ChannelStatus> Channels,
    IReadOnlyList<MetricSample> History);

/// <summary>
/// The game core shared by the TCP and WebSocket listeners. It owns sessions, the world, combat,
/// chat and persistence. Networking lives in the host; persistence goes through EF Core.
/// Feature areas are split across partial files (Inventory, Skills, Social, Economy, Progress, Gm).
/// </summary>
public sealed partial class GameCore
{
    private static readonly Regex CharacterNamePattern = new("^[가-힣a-zA-Z0-9]{2,12}$", RegexOptions.Compiled);

    private readonly DbContextOptions<GameDbContext> _dbOptions;
    private readonly ServerOptions _options;
    private readonly IRandom _random;
    private readonly ILogger<GameCore>? _logger;
    private readonly IReadOnlyList<MonsterTemplate> _templates;
    private readonly LoginTicketStore _tickets;

    private readonly ConcurrentDictionary<string, GameSession> _byToken = new(StringComparer.Ordinal);
    private readonly ConcurrentDictionary<long, GameSession> _byAccount = new();

    /// <summary>Character id → session, used to deliver party/guild/whisper traffic.</summary>
    private readonly ConcurrentDictionary<long, GameSession> _byCharacter = new();

    private readonly object _worldGate = new();
    private readonly DateTimeOffset _startedAt = DateTimeOffset.UtcNow;
    private readonly DateTime _bootedAtUtc = DateTime.UtcNow;

    private long _lastPersistMs;
    private int _tickCounter;
    private volatile ServerPhase _phase = ServerPhase.Online;

    public GameCore(
        DbContextOptions<GameDbContext> dbOptions,
        ServerOptions options,
        IRandom? random = null,
        ILogger<GameCore>? logger = null,
        IEnumerable<MonsterTemplate>? templates = null,
        LoginTicketStore? tickets = null)
    {
        _dbOptions = dbOptions;
        _options = options;
        _random = random ?? SharedRandom.Instance;
        _logger = logger;
        _templates = templates?.ToList()
                     ?? (MvpProfile.Catalog?.MonsterTemplates ?? Seeding.SeedWorld.Templates).ToList();
        _tickets = tickets ?? new LoginTicketStore();
        World = new GameWorld(Seeding.SeedWorld.Maps, _templates, _random, MvpProfile.Catalog?.SpawnPlan, MvpProfile.Catalog?.World);
        Metrics = new ServerMetrics();
    }

    public GameWorld World { get; }

    public ServerMetrics Metrics { get; }

    public ServerOptions Options => _options;

    public LoginTicketStore Tickets => _tickets;

    /// <summary>ONLINE → DRAINING (no new logins) → MAINTENANCE (existing sessions closed).</summary>
    public ServerPhase Phase => _phase;

    public bool LoginAllowed => _phase == ServerPhase.Online;

    /// <summary>Switches the server phase and tells everyone. Audited by the caller when it is a command.</summary>
    public async Task SetPhaseAsync(ServerPhase phase, string actor, CancellationToken ct = default)
    {
        var previous = _phase;
        _phase = phase;

        var text = phase switch
        {
            ServerPhase.Draining => "서버 점검 준비: 신규 접속이 제한됩니다",
            ServerPhase.Maintenance => "서버 점검이 시작되었습니다",
            _ => "서버가 다시 열렸습니다",
        };

        if (phase == ServerPhase.Online)
        {
            _logger?.LogInformation("server phase {Previous} -> {Phase} by {Actor}", previous, phase, actor);
            return;
        }

        BroadcastSystemMessage(text);
        _logger?.LogInformation("server phase {Previous} -> {Phase} by {Actor}", previous, phase, actor);
        await Task.CompletedTask;
    }

    public int OnlinePlayers
    {
        get
        {
            lock (_worldGate)
            {
                return World.PlayerCount;
            }
        }
    }

    public IEnumerable<GameSession> Sessions => _byToken.Values;

    public GameSession? FindSessionByToken(string token) =>
        token.Length > 0 && _byToken.TryGetValue(token, out var session) ? session : null;

    public GameSession? FindSessionByAccount(long accountId) =>
        _byAccount.TryGetValue(accountId, out var session) ? session : null;

    /// <summary>
    /// Binds a session to the ClientLink that just authenticated it. A resume closes the previous
    /// link instead of leaving two sockets attached to one session.
    /// </summary>
    public void BindLink(GameSession session, Guid linkId, ISessionTransport transport, Action? cleanupPrevious)
    {
        session.BindLink(linkId, transport, cleanupPrevious);
        _byAccount[session.AccountId] = session;
        if (session.Player is not null)
        {
            _byCharacter[session.Player.CharacterId] = session;
        }
    }

    public GameSession? FindSessionByCharacter(long characterId) =>
        _byCharacter.TryGetValue(characterId, out var session) ? session : null;

    public GameSession? FindSessionByName(string name) =>
        _byCharacter.Values.FirstOrDefault(s =>
            s.InWorld && string.Equals(s.Player!.Name, name, StringComparison.Ordinal));

    // ---------------------------------------------------------------- login / characters

    public async Task<LoginResult> LoginAsync(LoginRequest request, ISessionTransport transport, CancellationToken ct = default)
    {
        var accountName = (request.Account ?? string.Empty).Trim();
        var password = request.Password ?? string.Empty;
        var resumed = TryResume(request.ResumeToken, transport);
        if (resumed is not null)
        {
            return resumed;
        }

        if (accountName.Length < 3 || password.Length < 4)
        {
            Metrics.Error();
            return Fail(ErrorCode.BadRequest, "아이디는 3자, 비밀번호는 4자 이상이어야 합니다");
        }

        await using var db = new GameDbContext(_dbOptions);
        var account = await db.Accounts.FirstOrDefaultAsync(a => a.Username == accountName, ct);
        var created = false;

        if (account is null)
        {
            if (!_options.AllowAutoRegistration)
            {
                Metrics.Error();
                return Fail(ErrorCode.InvalidCredentials, ErrorCodeText.Describe(ErrorCode.InvalidCredentials));
            }

            account = new Account
            {
                Username = accountName,
                PasswordHash = PasswordHasher.Hash(password),
                CreatedAtUtc = DateTime.UtcNow,
            };
            db.Accounts.Add(account);
            await db.SaveChangesAsync(ct);
            created = true;
        }
        else if (!PasswordHasher.Verify(password, account.PasswordHash))
        {
            Metrics.Error();
            return Fail(ErrorCode.InvalidCredentials, ErrorCodeText.Describe(ErrorCode.InvalidCredentials));
        }

        var result = await CompleteLoginAsync(db, account, transport, created, "password", ct);
        return result;
    }

    /// <summary>Game login with a one-time ticket from the login server (no password on this socket).</summary>
    public async Task<LoginResult> LoginWithTicketAsync(TicketLoginRequest request, ISessionTransport transport, CancellationToken ct = default)
    {
        var resumed = TryResume(request.ResumeToken, transport);
        if (resumed is not null)
        {
            return resumed;
        }

        var ticket = _tickets.RedeemTicket(request.Ticket);
        if (ticket is null)
        {
            Metrics.Error();
            return Fail(ErrorCode.TicketInvalid, ErrorCodeText.Describe(ErrorCode.TicketInvalid));
        }

        if (ticket.IsExpired)
        {
            Metrics.Error();
            return Fail(ErrorCode.TicketExpired, ErrorCodeText.Describe(ErrorCode.TicketExpired));
        }

        await using var db = new GameDbContext(_dbOptions);
        var account = await db.Accounts.FirstOrDefaultAsync(a => a.Id == ticket.AccountId, ct);
        if (account is null)
        {
            Metrics.Error();
            return Fail(ErrorCode.AccountNotFound, ErrorCodeText.Describe(ErrorCode.AccountNotFound));
        }

        return await CompleteLoginAsync(db, account, transport, false, "ticket", ct);
    }

    private LoginResult? TryResume(string? resumeToken, ISessionTransport transport)
    {
        if (string.IsNullOrWhiteSpace(resumeToken) || !_byToken.TryGetValue(resumeToken, out var resumed))
        {
            return null;
        }

        // close 처리(OnTransportClosed)와 같은 게이트를 잡는다. close 처리가 이미 "내 전송" 확인을
        // 통과했더라도 여기서 직렬화되므로, 재부착이 끝난 뒤에 그 close 처리가 세션을 다시 닫는 일은
        // 없다(5-1). 반대로 close 처리가 먼저 끝났으면 닫힌 세션을 되살려 재입장을 요구한다.
        lock (resumed.LifecycleGate)
        {
            // 게이트를 기다리는 사이 만료 정리(PruneExpiredSessions)가 토큰을 회수했을 수 있다.
            if (!_byToken.TryGetValue(resumeToken, out var current) || !ReferenceEquals(current, resumed))
            {
                return null;
            }

            var age = DateTime.UtcNow - resumed.LastSeen.UtcDateTime;
            if (age > TimeSpan.FromSeconds(_options.ReconnectGraceSeconds))
            {
                RemoveSession(resumed);
                return null;
            }

            resumed.Reattach(transport);

            // A resumed session must be visible to the tick loop again: OnTransportClosed removed it
            // from the account index, and without this the player never receives a snapshot.
            _byAccount[resumed.AccountId] = resumed;
            if (resumed.Player is not null)
            {
                _byCharacter[resumed.Player.CharacterId] = resumed;
            }

            resumed.NeedsReenterWorld = !resumed.InWorld && resumed.Player is not null;
            Metrics.Login();
            Metrics.Reconnect();
            _logger?.LogInformation("session resumed account={Account} inWorld={InWorld}", resumed.AccountName, resumed.InWorld);
            return new LoginResult(true, ErrorCode.None,
                resumed.InWorld ? "세션을 이어갑니다" : "세션을 이어갑니다. 캐릭터를 다시 진입해 주세요",
                resumed.Token, resumed.AccountName, resumed.Player is null ? 0 : 1, false);
        }
    }



    private async Task<LoginResult> CompleteLoginAsync(GameDbContext db, Account account, ISessionTransport transport, bool created, string via, CancellationToken ct)
    {
        if (!LoginAllowed)
        {
            Metrics.Error();
            return Fail(ErrorCode.Maintenance, ErrorCodeText.Describe(ErrorCode.Maintenance));
        }

        // A temporary ban lifts by itself once its window passed.
        if (account.IsBanned && account.BanUntilUtc is not null && account.BanUntilUtc <= DateTime.UtcNow)
        {
            account.IsBanned = false;
            account.BanReason = string.Empty;
            account.BanUntilUtc = null;
            await db.SaveChangesAsync(ct);
        }

        // Development bootstrap: configured account names become ADMIN so // commands can be tested.
        if (account.GmLevel < AccessLevels.Admin &&
            _options.GmAccountNames.Any(n => string.Equals(n, account.Username, StringComparison.OrdinalIgnoreCase)))
        {
            account.GmLevel = AccessLevels.Admin;
            await db.SaveChangesAsync(ct);
        }

        if (account.IsBanned)
        {
            Metrics.Error();
            var reason = string.IsNullOrWhiteSpace(account.BanReason) ? string.Empty : $" ({account.BanReason})";
            var until = account.BanUntilUtc is null ? string.Empty : $" · 해제 {account.BanUntilUtc:yyyy-MM-dd HH:mm} UTC";
            return new LoginResult(false, ErrorCode.AccountBanned,
                ErrorCodeText.Describe(ErrorCode.AccountBanned) + reason + until, string.Empty, account.Username, 0, false);
        }

        if (_byToken.Count >= _options.MaxConnections)
        {
            Metrics.Error();
            return Fail(ErrorCode.ServerFull, ErrorCodeText.Describe(ErrorCode.ServerFull));
        }

        // Duplicate login policy: the new session wins and the old one is closed with a notice.
        if (_byAccount.TryGetValue(account.Id, out var previous) && !previous.IsClosed)
        {
            Send(previous, Opcode.ErrorResult,
                new ErrorResult(ErrorCode.DuplicateLogin, "다른 곳에서 접속하여 종료됩니다", Opcode.None).Encode());
            previous.Transport.Close("다른 곳에서 접속했습니다");
            LeaveWorld(previous);
            RemoveSession(previous);
            _logger?.LogInformation("duplicate login closed previous session account={Account}", account.Username);
        }

        var session = new GameSession
        {
            AccountId = account.Id,
            AccountName = account.Username,
            Transport = transport,
            GmLevel = account.GmLevel,
        };

        _byToken[session.Token] = session;
        _byAccount[account.Id] = session;

        account.LastLoginAtUtc = DateTime.UtcNow;
        await db.SaveChangesAsync(ct);

        var characterCount = await db.Characters.CountAsync(c => c.AccountId == account.Id && c.DeletedAtUtc == null, ct);
        Metrics.Login();
        _logger?.LogInformation("login account={Account} via={Via} remote={Remote} created={Created}",
            account.Username, via, transport.RemoteEndPoint, created);

        return new LoginResult(true, ErrorCode.None, created ? "계정을 만들고 로그인했습니다" : "로그인 성공",
            session.Token, account.Username, characterCount, created);
    }

    public async Task<CharacterListResponse> ListCharactersAsync(GameSession session, CancellationToken ct = default)
    {
        await using var db = new GameDbContext(_dbOptions);
        var characters = await db.Characters
            .Where(c => c.AccountId == session.AccountId && c.DeletedAtUtc == null)
            .OrderBy(c => c.Id)
            .Select(c => new CharacterSummary(c.Id, c.Name, c.Class, c.Level, c.Exp, c.Hp, c.MaxHp, c.Gold, c.MapId, c.Guild))
            .ToListAsync(ct);

        var pending = await db.Characters.CountAsync(c => c.AccountId == session.AccountId && c.DeletedAtUtc != null, ct);
        var notice = pending > 0 ? $"캐릭터 목록 (삭제 대기 {pending}명)" : "캐릭터 목록";
        return new CharacterListResponse(characters, notice, ErrorCode.None);
    }

    public async Task<CharacterListResponse> CreateCharacterAsync(GameSession session, CreateCharacterRequest request, CancellationToken ct = default)
    {
        var name = (request.Name ?? string.Empty).Trim();

        // Convention: an empty name asks for the character list instead of creating anything.
        if (name.Length == 0)
        {
            return await ListCharactersAsync(session, ct);
        }

        if (!CharacterNamePattern.IsMatch(name))
        {
            Metrics.Error();
            return new CharacterListResponse(Array.Empty<CharacterSummary>(),
                "이름은 한글·영문·숫자 2~12자만 사용할 수 있습니다", ErrorCode.InvalidCharacterName);
        }

        if (CharacterNameRules.ContainsBannedWord(name))
        {
            Metrics.Error();
            return new CharacterListResponse(Array.Empty<CharacterSummary>(),
                "사용할 수 없는 단어가 포함되어 있습니다", ErrorCode.InvalidCharacterName);
        }

        if (!ClassCatalog.IsValid(request.Class))
        {
            Metrics.Error();
            return new CharacterListResponse(Array.Empty<CharacterSummary>(), "직업 값이 올바르지 않습니다", ErrorCode.BadRequest);
        }

        await using var db = new GameDbContext(_dbOptions);

        if (await db.Characters.AnyAsync(c => c.Name == name, ct))
        {
            Metrics.Error();
            return new CharacterListResponse(Array.Empty<CharacterSummary>(), "이미 사용 중인 이름입니다", ErrorCode.DuplicateCharacterName);
        }

        var owned = await db.Characters.CountAsync(c => c.AccountId == session.AccountId, ct);
        if (owned >= _options.MaxCharactersPerAccount)
        {
            Metrics.Error();
            return new CharacterListResponse(Array.Empty<CharacterSummary>(), "캐릭터를 더 만들 수 없습니다", ErrorCode.CharacterLimitReached);
        }

        // 확장 계보(균형형·마법 근접·다무기)는 레벨/전직 퀘스트 조건을 만족해야 만든다.
        var classGate = ClassCatalog.ById(request.Class);
        if (classGate.IsExtension)
        {
            var gate = await ClassUnlockRule.CheckAsync(db, session.AccountId, classGate, ct);
            if (!gate.Allowed)
            {
                Metrics.Error();
                return new CharacterListResponse(Array.Empty<CharacterSummary>(), gate.Message, ErrorCode.RequirementNotMet);
            }
        }

        var character = new Character
        {
            AccountId = session.AccountId,
            Name = name,
            Class = request.Class,
            Level = 1,
            Exp = 0,
            Hp = _options.StartingHp,
            MaxHp = _options.StartingHp,
            Mp = _options.StartingMp,
            MaxMp = _options.StartingMp,
            Gold = _options.StartingGold,
            MapId = Seeding.SeedWorld.Maps[0].Id,
            Channel = 0,
            X = Seeding.SeedWorld.Maps[0].Width / 2,
            Y = Seeding.SeedWorld.Maps[0].Height / 2,
            CreatedAtUtc = DateTime.UtcNow,
            Str = StatFormulas.BaseStat,
            Spr = StatFormulas.BaseStat,
            Dex = StatFormulas.BaseStat,
            Pow = StatFormulas.BaseStat,
            StatPoints = 0,
        };

        // MVP 프로필: 직업별 base 스탯·HP/MP 와 스폰 좌표(world.json 마을 스폰)를 쓴다.
        var mvpClass = MvpProfile.Catalog?.Class(request.Class);
        if (mvpClass is not null)
        {
            var derived = MvpCatalog.Derive(mvpClass, 1);
            character.Hp = derived.MaxHp;
            character.MaxHp = derived.MaxHp;
            character.Mp = derived.MaxMp;
            character.MaxMp = derived.MaxMp;
            character.Str = mvpClass.Str;
            character.Spr = mvpClass.Int;
            character.Dex = mvpClass.Agi;
            character.Pow = mvpClass.Vit;
            var (spawnX, spawnY) = MvpProfile.Catalog!.PlayerSpawn;
            character.X = spawnX;
            character.Y = spawnY;
        }

        db.Characters.Add(character);
        await db.SaveChangesAsync(ct);

        // Starting kit: a weapon the class can actually wear (design value).
        await GrantStartingKitAsync(db, character, ct);

        _logger?.LogInformation("character created account={Account} name={Name} class={Class}",
            session.AccountName, name, request.Class);

        var list = await ListCharactersAsync(session, ct);
        return list with { Notice = "캐릭터를 만들었습니다" };
    }

    private async Task GrantStartingKitAsync(GameDbContext db, Character character, CancellationToken ct)
    {
        var classDef = ClassCatalog.ById(character.Class);
        // Starting weapons come from seed classes.json startingWeapons; without seed data, the
        // cheapest weapon the class can wear is used.
        var weapons = classDef.StartingWeapons
            .Select(code => ItemCatalog.Find(code))
            .Where(item => item is not null)
            .Select(item => item!)
            .DistinctBy(item => item.Code)
            .ToList();

        if (weapons.Count == 0)
        {
            var fallback = ItemCatalog.All.FirstOrDefault(i =>
                i.Kind == ItemKinds.Weapon && i.RequiredLevel <= 1 && i.UsableBy(classDef.ClassId));
            if (fallback is not null)
            {
                weapons.Add(fallback);
            }
        }

        var armor = ItemCatalog.Find("ar_chest_01") ?? ItemCatalog.All.FirstOrDefault(i => i.Kind == ItemKinds.Armor && i.RequiredLevel <= 1);

        foreach (var definition in weapons.Concat(new[] { armor }))
        {
            if (definition is null)
            {
                continue;
            }

            var item = await db.Items.FirstOrDefaultAsync(i => i.Code == definition.Code, ct);
            if (item is null)
            {
                continue;
            }

            db.Inventory.Add(new InventoryEntry
            {
                CharacterId = character.Id,
                ItemId = item.Id,
                Quantity = 1,
                AcquiredAtUtc = DateTime.UtcNow,
            });
        }

        var ration = await db.Items.FirstOrDefaultAsync(i => i.Code == "field_ration", ct);
        if (ration is not null)
        {
            db.Inventory.Add(new InventoryEntry
            {
                CharacterId = character.Id,
                ItemId = ration.Id,
                Quantity = 5,
                AcquiredAtUtc = DateTime.UtcNow,
            });
        }

        await db.SaveChangesAsync(ct);
    }

    public async Task<EnterWorldResult> EnterWorldAsync(GameSession session, EnterWorldRequest request, CancellationToken ct = default)
    {
        var nowMs = ServerMetrics.NowMs();

        // A client that re-enters while it is still in the world (resume replay, duplicate packet)
        // gets a normal re-entry plus an immediate snapshot instead of E15 AlreadyInWorld.
        if (session.InWorld && session.Player is not null && session.Entity is not null
            && session.Player.CharacterId == request.CharacterId)
        {
            _byAccount[session.AccountId] = session;
            _byCharacter[session.Player.CharacterId] = session;
            session.NeedsReenterWorld = false;
            // A1: AoiKnown 을 비우지 않는다. 중복 EnterWorld 가 전체 EntityEnter 를 다시 쏘면
            // 클라이언트가 같은 엔티티를 새로 만든 것처럼 받고, 경계 엔티티가 재진입한다.
            // SendSnapshot 이 현재 관심 영역과의 차이만 계산한다.
            SendSnapshot(session, nowMs);
            _logger?.LogInformation("enter world re-entry account={Account} character={Character}",
                session.AccountName, session.Player.Name);
            return new EnterWorldResult(true, ErrorCode.None, "이미 월드에 있습니다", session.Entity.Id,
                session.Player.CharacterId, session.Player.Name, session.Player.Class, session.Player.Level,
                session.Player.Exp, session.Entity.Hp, session.Player.MaxHp, session.Player.Mp,
                session.Player.MaxMp, session.Player.Gold, session.Player.MapId, session.Player.Channel,
                session.Entity.X, session.Entity.Y);
        }

        await using var db = new GameDbContext(_dbOptions);
        var character = await db.Characters.FirstOrDefaultAsync(c => c.Id == request.CharacterId, ct);
        if (character is null || character.AccountId != session.AccountId)
        {
            Metrics.Error();
            return EnterFail(ErrorCode.CharacterNotFound, ErrorCodeText.Describe(ErrorCode.CharacterNotFound));
        }

        if (character.DeletedAtUtc is not null)
        {
            Metrics.Error();
            return EnterFail(ErrorCode.CharacterDeleted, "삭제 대기 중인 캐릭터입니다. 복구 후 접속하세요");
        }

        var account = await db.Accounts.FirstAsync(a => a.Id == session.AccountId, ct);
        if (account.IsBanned)
        {
            Metrics.Error();
            return EnterFail(ErrorCode.AccountBanned, ErrorCodeText.Describe(ErrorCode.AccountBanned));
        }

        var channel = Math.Clamp(request.Channel, 0, 4);

        // Resume path: the session still holds the live character state; it wins over the last
        // database snapshot so the player reappears exactly where they dropped.
        var previous = session.Player is not null && session.Player.CharacterId == character.Id ? session.Player : null;

        var player = new PlayerState
        {
            CharacterId = character.Id,
            Name = character.Name,
            Class = character.Class,
            Level = character.Level,
            Exp = character.Exp,
            Hp = Math.Clamp(previous?.Hp ?? character.Hp, 1, character.MaxHp),
            MaxHp = character.MaxHp,
            Mp = Math.Clamp(previous?.Mp ?? character.Mp, 0, character.MaxMp),
            MaxMp = character.MaxMp,
            Gold = character.Gold,
            MapId = character.MapId,
            Channel = channel,
            X = previous?.X ?? character.X,
            Y = previous?.Y ?? character.Y,
            Str = character.Str,
            Spr = character.Spr,
            Dex = character.Dex,
            Pow = character.Pow,
            StatPoints = character.StatPoints,
            Honor = character.Honor,
            PvpKills = character.PvpKills,
            PvpDeaths = character.PvpDeaths,
        };

        // MVP 프로필: 레벨업 성장치는 직업 growth.hp/mp 에서 온다.
        var mvpClass = MvpProfile.Catalog?.Class(character.Class);
        if (mvpClass is not null)
        {
            player.GrowthHp = mvpClass.GrowthHp;
            player.GrowthMp = mvpClass.GrowthMp;
        }

        // Session-scoped state loads fresh on every world entry.
        session.GmLevel = account.GmLevel;
        session.Cooldowns.Clear();
        session.Effects.Clear();
        session.EffectAttackDelta = 0;
        session.EffectDefenseDelta = 0;
        session.Dead = false;
        session.RespawnAtMs = 0;
        session.LearnedSkills.Clear();
        foreach (var skill in await db.CharacterSkills.Where(s => s.CharacterId == character.Id).ToListAsync(ct))
        {
            session.LearnedSkills.Add(skill.SkillId);
        }

        session.BlockedNames.Clear();
        foreach (var block in await db.Blocks.Where(b => b.CharacterId == character.Id).ToListAsync(ct))
        {
            session.BlockedNames.Add(block.BlockedName);
        }

        var membership = await db.GuildMembers.FirstOrDefaultAsync(m => m.CharacterId == character.Id, ct);
        if (membership is not null)
        {
            var guild = await db.Guilds.FirstOrDefaultAsync(g => g.Id == membership.GuildId, ct);
            session.GuildId = membership.GuildId;
            session.GuildRank = membership.Rank;
            session.GuildName = guild?.Name ?? string.Empty;
        }
        else
        {
            session.GuildId = 0;
            session.GuildRank = 0;
            session.GuildName = string.Empty;
        }

        await RecomputeStatsAsync(db, session, player, ct);

        Entity entity;
        lock (_worldGate)
        {
            var existing = World.Entities.FirstOrDefault(e => e.CharacterId == player.CharacterId);
            if (existing is null)
            {
                entity = World.AddPlayer(player.Name, player.CharacterId, session.AccountId, session.Id,
                    player.X, player.Y, player.Hp, player.MaxHp, player.Mp, player.MaxMp, player.Level, player.MapId);
            }
            else
            {
                entity = existing;
                entity.Hp = player.Hp;
                entity.X = player.X;
                entity.Y = player.Y;
                entity.MapId = player.MapId;
                entity.IsDead = false;
            }

            entity.Attack = player.AttackPhysical;
            entity.Defense = player.Defense;
            entity.Accuracy = player.Accuracy;
            entity.Evasion = player.Evasion;
        }

        session.Player = player;
        session.Entity = entity;
        session.LastPersistedGold = character.Gold;
        _byCharacter[player.CharacterId] = session;

        character.LastSeenUtc = DateTime.UtcNow;
        character.Channel = channel;
        await db.SaveChangesAsync(ct);

        // Re-register in both indexes: a resume removed the account entry and the tick loop would
        // otherwise never build a snapshot for this player again.
        _byAccount[session.AccountId] = session;
        _byCharacter[player.CharacterId] = session;
        session.NeedsReenterWorld = false;

        // First snapshot immediately (no waiting for the next snapshot tick).
        // AOI 상태는 세션 단위로 유지한다 — 재접속이면 엔티티 id 가 바뀌므로 차이 계산이
        // 이탈·진입을 그대로 만들어 내고, 새 연결이면 AoiKnown 이 비어 있어 전체가 진입이 된다.
        SendSnapshot(session, nowMs);

        _logger?.LogInformation("enter world account={Account} character={Character} channel={Channel} pos={X},{Y}",
            session.AccountName, player.Name, channel, entity.X, entity.Y);

        return new EnterWorldResult(true, ErrorCode.None, "월드에 진입했습니다", entity.Id, player.CharacterId,
            player.Name, player.Class, player.Level, player.Exp, player.Hp, player.MaxHp,
            player.Mp, player.MaxMp, player.Gold, player.MapId, channel, entity.X, entity.Y);
    }

    // ---------------------------------------------------------------- in-world actions

    public MoveRequest? ValidateMove(GameSession session, MoveRequest request)
    {
        MvpWorldPortal? crossed = null;
        if (!session.InWorld || session.Entity is null)
        {
            SendError(session, ErrorCode.NotInWorld, Opcode.Move);
            return null;
        }

        if (!session.Limiter.TryAcquire("move", _options.PacketsPerSecond, _options.PacketsPerSecond, ServerMetrics.NowMs()))
        {
            SendError(session, ErrorCode.RateLimited, Opcode.Move);
            return null;
        }

        lock (_worldGate)
        {
            if (session.Dead || !session.Entity.IsAlive)
            {
                SendError(session, ErrorCode.Dead, Opcode.Move);
                return null;
            }

            // Rejects teleports: at most 8 tiles per request.
            if (!World.TryMove(session.Entity, request.X, request.Y, 8, out _))
            {
                return null;
            }

            // C1: 출발 포털 타일에 도착하면 목적지 지역 좌표로 전환한다(world.json portals 8개).
            crossed = World.PortalAt(session.Entity.X, session.Entity.Y);
            if (crossed is not null)
            {
                World.Teleport(session.Entity, crossed.ToX, crossed.ToY);
            }
        }

        session.LastSeen = DateTimeOffset.UtcNow;
        session.Player!.X = session.Entity.X;
        session.Player.Y = session.Entity.Y;

        if (crossed is not null)
        {
            NotifyZoneChange(session, crossed);
        }

        return request;
    }

    /// <summary>포털로 지역이 바뀐 것을 클라이언트에 알린다(MapChangeResult + 즉시 스냅샷).</summary>
    private void NotifyZoneChange(GameSession session, MvpWorldPortal portal)
    {
        var entity = session.Entity!;
        var region = World.Terrain?.Region(portal.ToMap);
        var name = region?.Name ?? portal.ToMap;
        var message = $"{name} 에 도착했습니다";

        session.PendingEvents.Add($"[이동] {message}");
        Send(session, Opcode.MapChangeResult, new MapChangeResult(true, ErrorCode.None, message,
            entity.MapId, name, entity.X, entity.Y).Encode());
        SendSnapshot(session, ServerMetrics.NowMs());
        _logger?.LogInformation("zone change account={Account} portal={Portal} region={Region} pos={X},{Y}",
            session.AccountName, portal.Id, portal.ToMap, entity.X, entity.Y);
    }

    /// <summary>Moves the player to a connected seed map and answers with the new position.</summary>
    public bool ChangeMap(GameSession session, ChangeMapRequest request)
    {
        if (!session.InWorld || session.Entity is null || session.Player is null)
        {
            SendError(session, ErrorCode.NotInWorld, Opcode.ChangeMap);
            return false;
        }

        MapChangeResult result;
        lock (_worldGate)
        {
            if (!World.HasMap(request.TargetMapId))
            {
                result = new MapChangeResult(false, ErrorCode.BadRequest, "없는 지역입니다", session.Entity.MapId,
                    World.MapFor(session.Entity.MapId).Name, session.Entity.X, session.Entity.Y);
                Send(session, Opcode.MapChangeResult, result.Encode());
                return false;
            }

            if (!World.ChangeMap(session.Entity, request.TargetMapId, out _))
            {
                result = new MapChangeResult(false, ErrorCode.BadRequest, "연결되지 않은 지역입니다", session.Entity.MapId,
                    World.MapFor(session.Entity.MapId).Name, session.Entity.X, session.Entity.Y);
                Send(session, Opcode.MapChangeResult, result.Encode());
                return false;
            }

            var map = World.MapFor(session.Entity.MapId);
            session.Player.MapId = map.Id;
            session.Player.X = session.Entity.X;
            session.Player.Y = session.Entity.Y;
            result = new MapChangeResult(true, ErrorCode.None, $"{map.Name} 에 도착했습니다", map.Id, map.Name,
                session.Entity.X, session.Entity.Y);
        }

        Send(session, Opcode.MapChangeResult, result.Encode());
        SendSnapshot(session, ServerMetrics.NowMs());
        return true;
    }

    public bool Chat(GameSession session, ChatRequest request) =>
        Chat(session, new ChatRequestEx(request.Text, request.Scope, string.Empty));

    public void Ping(GameSession session, PingRequest request)
    {
        var pong = new PongResponse(request.ClientTimeMs, ServerMetrics.NowMs(), OnlinePlayers);
        Send(session, Opcode.Pong, pong.Encode());
    }

    // ---------------------------------------------------------------- tick

    /// <summary>One simulation step: world update, AI events, effects, regeneration, snapshots and persistence.</summary>
    public void Tick(long nowMs)
    {
        var started = Stopwatch.GetTimestamp();
        _tickCounter++;

        List<GameSession> snapshotTargets;
        List<WorldEvent> worldEvents;
        List<(GameSession Session, List<int> Expired)> expiredEffects = new();

        lock (_worldGate)
        {
            World.Tick(nowMs);

            foreach (var session in _byAccount.Values)
            {
                if (!session.InWorld || session.Entity is null || session.Player is null)
                {
                    continue;
                }

                TickEffects(session, nowMs, expiredEffects);

                if (_tickCounter % _options.TickRate == 0 && session.Entity.IsAlive)
                {
                    session.Entity.Hp = Math.Min(session.Player.MaxHp, session.Entity.Hp + 3);
                    session.Player.Hp = session.Entity.Hp;
                    session.Player.Mp = Math.Min(session.Player.MaxMp, session.Player.Mp + 5);
                    session.Entity.Mp = session.Player.Mp;
                }
            }

            worldEvents = World.DrainEvents().ToList();
            snapshotTargets = _byAccount.Values.Where(s => s.InWorld).ToList();
        }

        foreach (var evt in worldEvents)
        {
            ApplyWorldEvent(evt, nowMs);
        }

        foreach (var (session, expired) in expiredEffects)
        {
            if (expired.Count > 0)
            {
                SendEffects(session, nowMs);
            }
        }

        AutoRespawnDeadPlayers(nowMs);

        if (_tickCounter % Math.Max(1, _options.SnapshotEveryTicks) == 0)
        {
            foreach (var session in snapshotTargets)
            {
                SendSnapshot(session, nowMs);
            }
        }

        var elapsedMs = (Stopwatch.GetTimestamp() - started) * 1000.0 / Stopwatch.Frequency;
        Metrics.OnlinePlayers = OnlinePlayers;
        Metrics.RecordTick(elapsedMs);
        PruneExpiredSessions(nowMs);

        if (nowMs - _lastPersistMs >= 5000)
        {
            _lastPersistMs = nowMs;
            _ = PersistAllAsync();
        }
    }

    /// <summary>AOI 반경(<see cref="ServerOptions.AoiRadius"/>) 안의 엔티티만 싣는 스냅샷.</summary>
    public WorldSnapshot BuildSnapshot(GameSession session, long nowMs)
    {
        lock (session.AoiGate)
        {
            return BuildSnapshot(session, nowMs, CollectAoi(session, _options.AoiRadius, session.AoiKnown));
        }
    }

    // ---------------------------------------------------------------- manager hooks

    /// <summary>Force-closes the session of an account. Returns true when one was connected.</summary>
    public bool KickAccount(long accountId, string reason)
    {
        if (!_byAccount.TryGetValue(accountId, out var session))
        {
            return false;
        }

        // 강제 종료도 종료 처리다 — 재접속(resume)과 겹쳐 되살아나지 않게 같은 게이트를 잡는다(5-1).
        lock (session.LifecycleGate)
        {
            Send(session, Opcode.ErrorResult, new ErrorResult(ErrorCode.AccountBanned, reason, Opcode.None).Encode());
            PersistBeforeLeaving(session);
            LeaveWorld(session);
            RemoveSession(session);
            session.Transport.Close(reason);
            _logger?.LogInformation("kick account={Account} reason={Reason}", session.AccountName, reason);
            return true;
        }
    }

    public void BroadcastSystemMessage(string text)
    {
        var message = new ChatBroadcast(ChatBroadcast.ScopeSystem, "운영자", text, ServerMetrics.NowMs());
        foreach (var session in _byAccount.Values.Where(s => s.InWorld))
        {
            Send(session, Opcode.ChatBroadcast, message.Encode());
            session.PendingEvents.Add($"[공지] {text}");
        }
    }

    public void Disconnect(GameSession session, string reason)
    {
        // 운영자 종료도 종료 처리다 — 재접속과 겹쳐 되살아나지 않게 같은 게이트를 잡는다(5-1).
        lock (session.LifecycleGate)
        {
            PersistBeforeLeaving(session);
            LeaveWorld(session);
            RemoveSession(session);
            session.Transport.Close(reason);
        }
    }

    /// <summary>
    /// The socket went away. The world entry is released at once, but the reconnect token stays
    /// valid for <see cref="ServerOptions.ReconnectGraceSeconds"/> so a flaky mobile link can resume.
    /// </summary>
    public void OnTransportClosed(GameSession session) => OnTransportClosed(session, null);

    /// <summary>
    /// The socket went away. A close notification from a link the session no longer owns is ignored,
    /// so a stale connection cannot tear down the session its replacement just rebuilt.
    /// </summary>
    public void OnTransportClosed(GameSession session, ISessionTransport? transport)
    {
        // 확인부터 Close() 까지가 한 임계 구역이어야 한다. 예전에는 확인을 통과한 뒤 DB 저장(수 ms)을
        // 하는 사이 새 연결이 resume 으로 세션을 재부착했고, 이어서 진행된 이 처리가 그 세션을
        // _byAccount 에서 빼고 닫아 버렸다 — 성공 응답 뒤 모든 요청이 SessionExpired(5-1).
        lock (session.LifecycleGate)
        {
            if (transport is not null && !ReferenceEquals(session.Transport, transport))
            {
                _logger?.LogDebug("ignoring close from stale link account={Account}", session.AccountName);
                return;
            }

            // Persist position/HP/MP before the world entry disappears (defect: coordinates reset).
            PersistBeforeLeaving(session);
            LeaveWorld(session);
            _byAccount.TryRemove(session.AccountId, out _);
            session.LastSeen = DateTimeOffset.UtcNow;
            session.Close();
            _logger?.LogInformation("transport closed account={Account}", session.AccountName);
        }
    }

    /// <summary>Synchronously writes the live character row so a reconnect finds the same position.</summary>
    private void PersistBeforeLeaving(GameSession session)
    {
        if (session.Player is null)
        {
            return;
        }

        try
        {
            using var db = new GameDbContext(_dbOptions);
            var character = db.Characters.FirstOrDefault(c => c.Id == session.Player.CharacterId);
            if (character is null)
            {
                return;
            }

            ApplySessionToRow(session, character);
            db.SaveChanges();
            session.LastPersistedGold = character.Gold;
        }
        catch (Exception ex)
        {
            _logger?.LogWarning(ex, "persist on disconnect failed character={Character}", session.Player.Name);
        }
    }

    private void PruneExpiredSessions(long nowMs)
    {
        var graceMs = (long)(_options.ReconnectGraceSeconds * 1000);
        foreach (var session in _byToken.Values)
        {
            // 만료 판정과 회수를 원자로 한다 — 재접속이 그 사이에 세션을 되살리면
            // 방금 성공한 resume 의 세션을 회수해 버린다.
            lock (session.LifecycleGate)
            {
                if (session.IsClosed && nowMs - session.LastSeen.ToUnixTimeMilliseconds() > graceMs)
                {
                    RemoveSession(session);
                }
            }
        }

        if (_tickCounter % 100 == 0)
        {
            _tickets.Prune();
            PruneInvites();
        }
    }

    public ServerStatus GetStatus()
    {
        var channels = _byAccount.Values
            .Where(s => s.InWorld && s.Player is not null)
            .GroupBy(s => s.Player!.Channel)
            .Select(g => new ChannelStatus(g.Key, g.Count()))
            .OrderBy(c => c.Channel)
            .ToList();

        return new ServerStatus(_options.ServerName, _options.Version, _options.Port, _options.LoginPort,
            _options.BindAddress, _options.TickRate, Metrics.CurrentConnections, OnlinePlayers, Metrics.Tps,
            Metrics.LastTickMs, Metrics.TickCount, Metrics.TotalConnections, Metrics.TotalLogins,
            Metrics.TotalErrors, (long)(DateTimeOffset.UtcNow - _startedAt).TotalSeconds, _startedAt,
            channels, Metrics.History());
    }

    // ---------------------------------------------------------------- helpers

    private void LeaveWorld(GameSession session)
    {
        if (session.Player is not null && session.Entity is not null)
        {
            PersistBeforeLeaving(session);
        }

        lock (_worldGate)
        {
            if (session.Entity is not null)
            {
                World.RemovePlayer(session.Entity.Id);
            }

            session.Entity = null;
        }

        if (session.Player is not null)
        {
            _byCharacter.TryRemove(session.Player.CharacterId, out _);
            LeavePartyOnDisconnect(session);
            CancelTradeOnDisconnect(session);
        }
    }

    private void RemoveSession(GameSession session)
    {
        _byToken.TryRemove(session.Token, out _);
        _byAccount.TryRemove(session.AccountId, out _);
        if (session.Player is not null)
        {
            _byCharacter.TryRemove(session.Player.CharacterId, out _);
        }

        session.Close();
    }

    private void BroadcastToChannel(int channel, ChatBroadcast message)
    {
        var frame = FrameCodec.Encode(Opcode.ChatBroadcast, message.Encode());
        foreach (var session in _byAccount.Values)
        {
            if (session.InWorld && session.Player?.Channel == channel)
            {
                _ = session.Transport.SendFrameAsync(frame);
                Metrics.FrameSent();
            }
        }
    }

    internal void Send(GameSession session, Opcode opcode, byte[] body)
    {
        if (session.IsClosed)
        {
            return;
        }

        _ = session.Transport.SendFrameAsync(FrameCodec.Encode(opcode, body));
        Metrics.FrameSent();
    }

    internal void SendError(GameSession session, ErrorCode code, Opcode related, string? message = null) =>
        Send(session, Opcode.ErrorResult, new ErrorResult(code, message ?? ErrorCodeText.Describe(code), related).Encode());

    private static LoginResult Fail(ErrorCode code, string message) =>
        new(false, code, message, string.Empty, string.Empty, 0, false);

    private static EnterWorldResult EnterFail(ErrorCode code, string message) =>
        new(false, code, message, 0, 0, string.Empty, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);

    /// <summary>Public wrapper used by the manager console (same code path as the game loop).</summary>
    public StatUpdate BuildStatUpdatePublic(GameSession session) => BuildStatUpdate(session);

    /// <summary>Public wrapper used by the manager console.</summary>
    public Task SaveCharacterPublicAsync(GameSession session, CancellationToken ct = default) => SaveCharacterAsync(session, ct);

    /// <summary>Rewrites the character row from the session state (called after any change). Returns false on failure.</summary>
    internal async Task<bool> SaveCharacterAsync(GameSession session, CancellationToken ct = default)
    {
        if (session.Player is null)
        {
            return false;
        }

        try
        {
            await using var db = new GameDbContext(_dbOptions);
            var character = await db.Characters.FirstOrDefaultAsync(c => c.Id == session.Player.CharacterId, ct);
            if (character is null)
            {
                return false;
            }

            ApplySessionToRow(session, character);
            await db.SaveChangesAsync(ct);
            session.LastPersistedGold = character.Gold;
            return true;
        }
        catch (Exception ex)
        {
            // B2: 저장 실패를 조용히 삼키지 않는다 — 호출자가 성공으로 보지 않도록 false 와 오류 계측을 남긴다.
            _logger?.LogWarning(ex, "save character failed character={Character}", session.Player.Name);
            Metrics.Error();
            return false;
        }
    }

    private static void ApplySessionToRow(GameSession session, Character character)
    {
        var player = session.Player!;
        var entity = session.Entity;

        character.Level = player.Level;
        character.Exp = player.Exp;
        character.Hp = entity?.Hp ?? player.Hp;
        character.MaxHp = player.MaxHp;
        character.Mp = player.Mp;
        character.MaxMp = player.MaxMp;
        character.Gold = player.Gold;
        character.X = entity?.X ?? player.X;
        character.Y = entity?.Y ?? player.Y;
        character.Channel = player.Channel;
        character.Str = player.Str;
        character.Spr = player.Spr;
        character.Dex = player.Dex;
        character.Pow = player.Pow;
        character.StatPoints = player.StatPoints;
        character.Honor = player.Honor;
        character.PvpKills = player.PvpKills;
        character.PvpDeaths = player.PvpDeaths;
        character.LastSeenUtc = DateTime.UtcNow;
    }

    /// <summary>Writes every in-world player back and picks up manager-side gold/level changes.</summary>
    public async Task PersistAllAsync()
    {
        var sessions = _byAccount.Values.Where(s => s.InWorld).ToList();
        if (sessions.Count == 0)
        {
            return;
        }

        foreach (var session in sessions)
        {
            var player = session.Player!;

            // B5: 사냥 보상(원자적 증가)과 주기 저장을 캐릭터 단위로 직렬화한다.
            var gate = EconomyGate(player.CharacterId);
            await gate.WaitAsync();
            try
            {
                await using var db = new GameDbContext(_dbOptions);
                var character = await db.Characters.FirstOrDefaultAsync(c => c.Id == player.CharacterId);
                if (character is null)
                {
                    continue;
                }

                // Currency and level can be changed from the manager console; the database wins —
                // but only when the row really holds a value this session did not write itself.
                // (다른 경로가 이미 커밋한 사냥 보상을 다시 덮어쓰지 않게 한다.)
                if (character.Gold != player.Gold && character.Gold != session.LastPersistedGold)
                {
                    player.Gold = character.Gold;
                }

                if (character.Level > player.Level)
                {
                    player.Level = character.Level;
                }

                ApplySessionToRow(session, character);
                await db.SaveChangesAsync();
                session.LastPersistedGold = character.Gold;
            }
            catch (Exception ex)
            {
                _logger?.LogWarning(ex, "periodic persist failed character={Character}", player.Name);
            }
            finally
            {
                gate.Release();
            }
        }
    }

    /// <summary>Audit rows written by in-game commands (same hash chain as the manager console).</summary>
    internal Task AuditAsync(string operatorName, int gmLevel, string action, string targetType,
        string targetId, string targetName, string reason, string detail) =>
        AuditAsync(operatorName, gmLevel, action, targetType, targetId, targetName, reason, detail,
            string.Empty, "ok", CancellationToken.None);

    internal async Task AuditAsync(string operatorName, int gmLevel, string action, string targetType,
        string targetId, string targetName, string reason, string detail, string ipAddress, string result,
        CancellationToken ct)
    {
        try
        {
            await using var db = new GameDbContext(_dbOptions);
            AuditChain.Append(db, operatorName, AccessLevels.Name((byte)Math.Clamp(gmLevel, 0, 3)), action,
                targetType, targetId, targetName, reason, detail, ipAddress, result);
            await db.SaveChangesAsync(ct);
        }
        catch (Exception ex)
        {
            _logger?.LogWarning(ex, "audit write failed action={Action}", action);
        }
    }

    private void PruneInvites()
    {
        foreach (var (characterId, invite) in _partyInvites.ToArray())
        {
            if (invite.IsExpired)
            {
                _partyInvites.TryRemove(characterId, out _);
            }
        }

        foreach (var (characterId, invite) in _tradeInvites.ToArray())
        {
            if (invite.IsExpired)
            {
                _tradeInvites.TryRemove(characterId, out _);
            }
        }

        foreach (var (characterId, invite) in _guildInvites.ToArray())
        {
            if (invite.IsExpired)
            {
                _guildInvites.TryRemove(characterId, out _);
            }
        }
    }

    /// <summary>
    /// Reserved words for character names. Korean words match anywhere; short Latin words match only
    /// as the whole name or when followed by a non-letter (so "admin01" is blocked but "gmstory" is not).
    /// </summary>
    private static readonly string[] KoreanBannedWords = { "운영자", "관리자", "시스템", "운영팀", "섹스", "씨발" };

    private static readonly string[] LatinBannedWords = { "admin", "gm", "system", "operator" };

    internal static class CharacterNameRules
    {
        public static bool ContainsBannedWord(string name)
        {
            if (KoreanBannedWords.Any(word => name.Contains(word, StringComparison.Ordinal)))
            {
                return true;
            }

            foreach (var word in LatinBannedWords)
            {
                var index = name.IndexOf(word, StringComparison.OrdinalIgnoreCase);
                if (index < 0)
                {
                    continue;
                }

                var atStart = index == 0;
                var after = index + word.Length;
                var followedByNonLetter = after >= name.Length || !char.IsLetter(name[after]);
                if (atStart && followedByNonLetter)
                {
                    return true;
                }
            }

            return false;
        }
    }
}
