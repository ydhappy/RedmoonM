using System.Diagnostics;
using System.Net.Sockets;
using System.Net.WebSockets;
using System.Text;
using System.Threading.Channels;
using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;

namespace RedmoonM.ClientSim;

internal sealed class SimOptions
{
    public string Host { get; private set; } = "127.0.0.1";
    public int Port { get; private set; } = 5555;
    public int WsPort { get; private set; } = 5556;
    public int LoginPort { get; private set; } = 5554;
    public string Scenario { get; private set; } = string.Empty;
    public List<string> GmCommands { get; init; } = new();
    public int Reconnects { get; private set; } = 10;
    public bool UseLoginServer { get; private set; }
    public int Clients { get; private set; } = 1;
    public int Seconds { get; private set; } = 10;
    public bool WebSocket { get; private set; }
    public int Channel { get; private set; }
    public int ResumeDelayMs { get; private set; } = 250;
    public string Password { get; private set; } = "sim-password";
    public string AccountPrefix { get; private set; } = "sim";
    public bool Quiet { get; private set; }

    /// <summary>Full WebSocket URL (ws:// or wss://), e.g. wss://host/ws. Overrides ws-port.</summary>
    public string? Url { get; private set; }

    public static SimOptions Parse(string[] args)
    {
        var options = new SimOptions();
        for (var i = 0; i < args.Length; i++)
        {
            var arg = args[i];
            string Next() => i + 1 < args.Length ? args[++i] : string.Empty;

            switch (arg)
            {
                case "--host": options.Host = Next(); break;
                case "--port": options.Port = int.Parse(Next()); break;
                case "--ws-port": options.WsPort = int.Parse(Next()); break;
                case "--login-port": options.LoginPort = int.Parse(Next()); break;
                case "--login-server": options.UseLoginServer = true; break;
                case "--gm": options.GmCommands.Add(Next()); break;
                case "--reconnects": options.Reconnects = Math.Max(1, int.Parse(Next())); break;
                case "--scenario":
                    options.Scenario = Next();
                    if (options.Scenario == "full")
                    {
                        options.UseLoginServer = true;
                    }
                    break;
                case "--clients": options.Clients = Math.Max(1, int.Parse(Next())); break;
                case "--seconds": options.Seconds = Math.Max(1, int.Parse(Next())); break;
                case "--channel": options.Channel = int.Parse(Next()); break;
                case "--resume-delay-ms": options.ResumeDelayMs = Math.Max(0, int.Parse(Next())); break;
                case "--password": options.Password = Next(); break;
                case "--prefix": options.AccountPrefix = Next(); break;
                case "--url":
                    options.Url = Next();
                    options.WebSocket = options.Url.StartsWith("ws", StringComparison.OrdinalIgnoreCase);
                    break;
                case "--ws": case "--websocket": options.WebSocket = true; break;
                case "--quiet": options.Quiet = true; break;
                case "--help": case "-h":
                    PrintUsage();
                    Environment.Exit(0);
                    break;
                default:
                    Console.Error.WriteLine($"알 수 없는 옵션: {arg}");
                    PrintUsage();
                    Environment.Exit(2);
                    break;
            }
        }

        return options;
    }

    public SimOptions WithClients(int clients) => new()
    {
        Host = Host,
        Port = Port,
        WsPort = WsPort,
        LoginPort = LoginPort,
        Clients = clients,
        Seconds = Seconds,
        WebSocket = WebSocket,
        Channel = Channel,
        ResumeDelayMs = ResumeDelayMs,
        Password = Password,
        AccountPrefix = AccountPrefix,
        Quiet = Quiet,
        Url = Url,
        Scenario = Scenario,
        UseLoginServer = UseLoginServer,
        GmCommands = new List<string>(GmCommands),
        Reconnects = Reconnects,
    };

    private static void PrintUsage()
    {
        Console.WriteLine("""
            RedmoonM.ClientSim — 접속/부하 테스트 클라이언트

              --host <주소>       기본 127.0.0.1
              --port <포트>       게임 TCP 포트 (기본 5555)
              --ws-port <포트>    WebSocket 포트 (기본 5556, /ws)
              --login-port <포트> 로그인 서버 포트 (기본 5554)
              --login-server      로그인 서버에서 티켓을 받아 접속 (비밀번호 로그인 대신)
              --scenario full     로그인→캐릭터→파티→길드→거래→전투→우편 시나리오 실행 (클라이언트 2명 이상)
              --scenario mvp      MVP 슬라이스 스모크: 로그인→캐릭터→입장→이동→스킬→상점→퀘스트 (TCP/WS 공통)
              --scenario verify   재시작 복원 검증: 로그인→캐릭터→입장 후 위치/재화/레벨/인벤 출력(상태 변경 없음)
              --gm "<명령>"       월드 진입 후 GM 명령 실행 (예: --gm "//who" --gm "//give simch01 wp_sword_01 1 검증")
              --scenario reconnect 끊기/재접속을 --reconnects 회 반복 (기본 10)해 스냅샷 수신 확인
              --reconnects <수>   reconnect 시나리오 반복 횟수
              --clients <수>      동시 접속 수 (기본 1)
              --seconds <초>      유지 시간 (기본 10)
              --ws                WebSocket(/ws) 경로로 접속
              --url <URL>         WebSocket 전체 주소(ws:// 또는 wss://, 예: wss://host/ws)
              --channel <번호>    진입 채널 (기본 0)
              --resume-delay-ms <ms> two 시나리오에서 소켓 종료 후 재접속까지 대기 (기본 250, 0이면 즉시 재접속)
              --prefix <문자열>   계정 접두사 (기본 sim → sim01, sim02 ...)
              --password <문자열> 계정 비밀번호 (기본 sim-password)
              --quiet             클라이언트별 상세 로그를 줄임
            """);
    }
}

internal interface ISimConnection : IAsyncDisposable
{
    Task ConnectAsync(CancellationToken ct);
    Task SendFrameAsync(byte[] frame, CancellationToken ct);
    Task<FrameMessage?> ReceiveAsync(CancellationToken ct);
}

internal sealed class TcpSimConnection : ISimConnection
{
    private readonly string _host;
    private readonly int _port;
    private readonly FrameDecoder _decoder = new();
    private TcpClient? _client;
    private NetworkStream? _stream;

    public TcpSimConnection(string host, int port)
    {
        _host = host;
        _port = port;
    }

    public string Endpoint => $"{_host}:{_port}";

    public async Task ConnectAsync(CancellationToken ct)
    {
        _client = new TcpClient { NoDelay = true };
        await _client.ConnectAsync(_host, _port, ct);
        _stream = _client.GetStream();
    }

    public async Task SendFrameAsync(byte[] frame, CancellationToken ct)
    {
        if (_stream is null)
        {
            throw new InvalidOperationException("not connected");
        }

        await _stream.WriteAsync(frame, ct);
        await _stream.FlushAsync(ct);
    }

    public async Task<FrameMessage?> ReceiveAsync(CancellationToken ct)
    {
        var buffer = new byte[8192];
        while (true)
        {
            if (_decoder.TryRead(out var frame))
            {
                return frame;
            }

            if (_stream is null)
            {
                return null;
            }

            var read = await _stream.ReadAsync(buffer, ct);
            if (read <= 0)
            {
                return null;
            }

            _decoder.Feed(buffer.AsSpan(0, read));
            if (_decoder.IsFaulted)
            {
                throw new ProtocolException($"frame error: {_decoder.LastError}");
            }
        }
    }

    /// <summary>Raw read used by the reconnect scenario, which manages its own framing.</summary>
    public async Task<int> ReadAsync(byte[] buffer, CancellationToken ct)
    {
        if (_stream is null)
        {
            return 0;
        }

        return await _stream.ReadAsync(buffer, ct);
    }

    public ValueTask DisposeAsync()
    {
        _stream?.Dispose();
        _client?.Dispose();
        return ValueTask.CompletedTask;
    }
}

internal sealed class WebSocketSimConnection : ISimConnection
{
    private readonly string _uri;
    private readonly ClientWebSocket _socket = new();
    private readonly FrameDecoder _decoder = new();

    public WebSocketSimConnection(string host, int port, string? url = null)
    {
        _uri = string.IsNullOrWhiteSpace(url) ? $"ws://{host}:{port}/ws" : url;
    }

    public string Endpoint => _uri;

    public async Task ConnectAsync(CancellationToken ct) => await _socket.ConnectAsync(new Uri(_uri), ct);

    public async Task SendFrameAsync(byte[] frame, CancellationToken ct) =>
        await _socket.SendAsync(frame, WebSocketMessageType.Binary, true, ct);

    public async Task<FrameMessage?> ReceiveAsync(CancellationToken ct)
    {
        var buffer = new byte[16 * 1024];
        while (true)
        {
            if (_decoder.TryRead(out var frame))
            {
                return frame;
            }

            if (_socket.State != WebSocketState.Open)
            {
                return null;
            }

            var result = await _socket.ReceiveAsync(buffer, ct);
            if (result.MessageType == WebSocketMessageType.Close)
            {
                return null;
            }

            _decoder.Feed(buffer.AsSpan(0, result.Count));
        }
    }

    /// <summary>Raw read used by the reconnect scenario, which manages its own framing.</summary>
    public async Task<int> ReadAsync(byte[] buffer, CancellationToken ct)
    {
        if (_socket.State != WebSocketState.Open)
        {
            return 0;
        }

        var result = await _socket.ReceiveAsync(buffer, ct);
        return result.MessageType == WebSocketMessageType.Close ? 0 : result.Count;
    }

    public async ValueTask DisposeAsync()
    {
        if (_socket.State == WebSocketState.Open)
        {
            try
            {
                await _socket.CloseAsync(WebSocketCloseStatus.NormalClosure, "done", CancellationToken.None);
            }
            catch (Exception)
            {
                // peer already gone
            }
        }

        _socket.Dispose();
    }
}

/// <summary>One simulated player: connect, login, create character, enter world, move/attack/chat.</summary>
internal sealed partial class SimClient
{
    private readonly SimOptions _options;
    private readonly int _index;
    private readonly string _account;
    private readonly string _characterName;
    private readonly Channel<FrameMessage> _inbox = Channel.CreateUnbounded<FrameMessage>();

    private ISimConnection? _connection;
    private WorldSnapshot? _lastSnapshot;
    private long? _characterId;
    private ushort _sequence;
    private int _sent;
    private int _received;
    private int _errors;
    private double _rttTotalMs;
    private int _rttCount;
    private int _kills;
    private int _level;
    private int _snapshots;

    public SimClient(SimOptions options, int index)
    {
        _options = options;
        _index = index;
        _account = $"{options.AccountPrefix}{index:00}";
        _characterName = $"{options.AccountPrefix}ch{index:00}";
    }

    public bool Success { get; private set; }

    public string Summary =>
        $"[{_account}] SUMMARY sent={_sent} recv={_received} snapshots={_snapshots} errors={_errors} kills={_kills} lv={_level} " +
        $"avgRtt={( _rttCount > 0 ? Math.Round(_rttTotalMs / _rttCount, 1) : -1)}ms success={Success}";

    private void Log(string message)
    {
        if (_options.Quiet && (_index > 3))
        {
            return;
        }

        Console.WriteLine($"[{_account}] {message}");
    }

    public async Task RunAsync(DateTimeOffset deadline, CancellationToken ct)
    {
        if (_options.Scenario == "reconnect")
        {
            await RunReconnectScenarioAsync(ct);
            return;
        }

        _connection = _options.WebSocket
            ? new WebSocketSimConnection(_options.Host, _options.WsPort, _options.Url)
            : new TcpSimConnection(_options.Host, _options.Port);

        await _connection.ConnectAsync(ct);
        Log($"CONNECT {(_options.WebSocket ? "ws" : "tcp")} {_options.Host}:{(_options.WebSocket ? _options.WsPort : _options.Port)}{(_options.WebSocket ? "/ws" : string.Empty)}");

        var reader = Task.Run(async () =>
        {
            try
            {
                while (!ct.IsCancellationRequested)
                {
                    var frame = await _connection.ReceiveAsync(ct);
                    if (frame is null)
                    {
                        break;
                    }

                    await _inbox.Writer.WriteAsync(frame.Value, ct);
                }
            }
            catch (Exception)
            {
                // connection closed
            }
            finally
            {
                _inbox.Writer.TryComplete();
            }
        }, ct);

        LoginResult? login;
        if (_options.UseLoginServer)
        {
            var ticket = await ObtainTicketAsync(ct);
            if (ticket is null)
            {
                Log("LOGIN fail: login server did not issue a ticket");
                return;
            }

            login = await TicketLoginAsync(ticket, ct);
        }
        else
        {
            login = await LoginAsync(ct);
        }

        if (login is null || !login.Success)
        {
            Log($"LOGIN fail: {login?.Message ?? "no response"} ({login?.Code})");
            return;
        }

        Log($"LOGIN ok account={login.AccountName} token={login.SessionToken[..8]}… characters={login.CharacterCount} created={login.AccountCreated}");

        long characterId;
        if (login.CharacterCount == 0)
        {
            var created = await CreateCharacterAsync(ct);
            if (created is null)
            {
                Log("CHARACTER create fail: no response");
                return;
            }

            var character = created.Characters.FirstOrDefault(c => c.Name == _characterName);
            if (character is null)
            {
                Log($"CHARACTER create fail: {created.Notice} ({created.Code})");
                return;
            }

            characterId = character.Id;
            Log($"CHARACTER created name={character.Name} id={character.Id} class={character.Class}");
        }
        else
        {
            var list = await ListCharactersAsync(ct);
            var character = list?.Characters.FirstOrDefault();
            if (character is null)
            {
                Log("CHARACTER list empty");
                return;
            }

            characterId = character.Id;
            Log($"CHARACTER exists name={character.Name} id={character.Id} level={character.Level}");
        }

        _characterId = characterId;
        var enter = await EnterWorldAsync(characterId, ct);
        if (enter is null || !enter.Success)
        {
            Log($"ENTER_WORLD fail: {enter?.Message ?? "no response"} ({enter?.Code})");
            return;
        }

        _level = enter.Level;
        Log($"ENTER_WORLD channel={enter.Channel} entity={enter.EntityId} map={enter.MapId} pos={enter.X},{enter.Y} hp={enter.Hp}/{enter.MaxHp} lv={enter.Level}");

        if (_options.GmCommands.Count > 0)
        {
            await RunGmCommandsAsync(ct);
            await reader.WaitAsync(TimeSpan.FromSeconds(1)).ContinueWith(_ => { }, TaskScheduler.Default);
            return;
        }

        if (_options.Scenario == "verify")
        {
            await RunVerifyScenarioAsync(ct);
            await reader.WaitAsync(TimeSpan.FromSeconds(1)).ContinueWith(_ => { }, TaskScheduler.Default);
            return;
        }

        if (_options.Scenario == "mvp")
        {
            await RunMvpScenarioAsync(ct);
            await reader.WaitAsync(TimeSpan.FromSeconds(1)).ContinueWith(_ => { }, TaskScheduler.Default);
            return;
        }

        if (_options.Scenario == "full")
        {
            var partnerName = $"{_options.AccountPrefix}ch02";
            if (_index == 1)
            {
                await RunScenarioAsync(deadline, ct, partnerName);
            }
            else
            {
                await RunPartnerAsync(deadline, ct);
            }

            await reader.WaitAsync(TimeSpan.FromSeconds(1)).ContinueWith(_ => { }, TaskScheduler.Default);
            return;
        }

        var tick = 0;
        while (DateTimeOffset.UtcNow < deadline && !ct.IsCancellationRequested)
        {
            tick++;
            await ActAsync(tick, ct);

            var until = DateTime.UtcNow.AddMilliseconds(1000);
            while (DateTime.UtcNow < until)
            {
                await DrainAsync(ct);
                await Task.Delay(50, ct);
            }

            if (_lastSnapshot is not null)
            {
                _level = _lastSnapshot.Level;
            }
        }

        Success = _snapshots > 0 && _received > 0;
        Log($"DONE snapshots={_snapshots} sent={_sent} recv={_received} errors={_errors} kills={_kills} lv={_level}");
        await reader.WaitAsync(TimeSpan.FromSeconds(2)).ContinueWith(_ => { }, TaskScheduler.Default);
    }

    private async Task ActAsync(int tick, CancellationToken ct)
    {
        if (_lastSnapshot is null)
        {
            return;
        }

        var me = _lastSnapshot.Entities.FirstOrDefault(e => e.EntityId == _lastSnapshot.SelfEntityId);
        var target = _lastSnapshot.Entities
            .Where(e => e.Kind == EntitySnapshot.KindMonster && e.Hp > 0)
            // Prefer the weakest monster nearby: a level-1 wolf dies within a few hits.
            .OrderBy(e => e.Level)
            .ThenBy(e => Math.Abs(e.X - _lastSnapshot.X) + Math.Abs(e.Y - _lastSnapshot.Y))
            .FirstOrDefault();

        if (target is not null && me is not null)
        {
            var distance = Math.Abs(target.X - me.X) + Math.Abs(target.Y - me.Y);
            if (distance <= 3)
            {
                Log($"ACT tick={tick} me={me.X},{me.Y} target={target.Name} dist={distance} -> ATTACK");
                await SendAsync(Opcode.Attack, new AttackRequest(target.EntityId, ++_sequence).Encode(), ct);
            }
            else
            {
                Log($"ACT tick={tick} me={me.X},{me.Y} target={target.Name} dist={distance} -> MOVE");
                var dx = Math.Sign(target.X - me.X) * Math.Min(8, Math.Abs(target.X - me.X));
                var dy = Math.Sign(target.Y - me.Y) * Math.Min(8, Math.Abs(target.Y - me.Y));
                await SendAsync(Opcode.Move, new MoveRequest(me.X + dx, me.Y + dy, ++_sequence).Encode(), ct);
            }
        }
        else
        {
            Log($"ACT tick={tick} no target (entities={_lastSnapshot.Entities.Count}) -> random move");
            var rnd = Random.Shared;
            await SendAsync(Opcode.Move, new MoveRequest(
                Math.Clamp(_lastSnapshot.X + rnd.Next(-3, 4), 0, 255),
                Math.Clamp(_lastSnapshot.Y + rnd.Next(-3, 4), 0, 255),
                ++_sequence).Encode(), ct);
        }

        if (tick % 2 == 0)
        {
            await SendAsync(Opcode.Ping, new PingRequest(DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()).Encode(), ct);
        }

        if (tick % 5 == 0)
        {
            await SendAsync(Opcode.Chat, new ChatRequest($"{_characterName} 이동 중 ({tick}s)", 1).Encode(), ct);
        }
    }

    private async Task DrainAsync(CancellationToken ct)
    {
        while (_inbox.Reader.TryRead(out var frame))
        {
            _received++;
            switch (frame.Opcode)
            {
                case Opcode.WorldSnapshot:
                {
                    var snapshot = WorldSnapshot.Parse(frame.Body);
                    _snapshots++;
                    _lastSnapshot = snapshot;
                    foreach (var evt in snapshot.Events)
                    {
                        if (evt.Contains("처치"))
                        {
                            _kills++;
                        }

                        Log($"EVENT {evt}");
                    }

                    if (_snapshots == 1 || _snapshots % 5 == 0)
                    {
                        Log($"SNAPSHOT tick={snapshot.Tick} entities={snapshot.Entities.Count} hp={snapshot.Hp}/{snapshot.MaxHp} " +
                            $"exp={snapshot.Exp} lv={snapshot.Level} gold={snapshot.Gold} pos={snapshot.X},{snapshot.Y} channel={snapshot.Channel} online={snapshot.OnlineInChannel}");
                    }

                    break;
                }

                case Opcode.Pong:
                {
                    var pong = PongResponse.Parse(frame.Body);
                    var rtt = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() - pong.ClientTimeMs;
                    _rttTotalMs += rtt;
                    _rttCount++;
                    break;
                }

                case Opcode.ChatBroadcast:
                {
                    var chat = ChatBroadcast.Parse(frame.Body);
                    Log($"CHAT({chat.Scope}) {chat.From}: {chat.Text}");
                    break;
                }

                case Opcode.ErrorResult:
                {
                    var error = ErrorResult.Parse(frame.Body);
                    _errors++;
                    Log($"ERROR {error.Code} {error.Message} (related={error.RelatedOpcode})");
                    break;
                }

                case Opcode.CombatEvent:
                {
                    var hit = CombatEvent.Parse(frame.Body);
                    Log($"COMBAT attacker={hit.AttackerEntityId} target={hit.TargetEntityId} dmg={hit.Damage} crit={hit.Critical} killed={hit.Killed} hp={hit.TargetHpLeft}");
                    break;
                }

                case Opcode.DeathNotice:
                {
                    var death = DeathNotice.Parse(frame.Body);
                    Log($"DEATH by {death.KillerName}: {death.Message} penalty={death.PenaltyExp}");
                    await SendAsync(Opcode.Respawn, Array.Empty<byte>(), ct);
                    break;
                }

                case Opcode.EffectsUpdate:
                {
                    var effects = EffectsUpdate.Parse(frame.Body);
                    Log($"EFFECTS count={effects.Effects.Count}");
                    break;
                }

                case Opcode.ChatDelivered:
                {
                    var chat = ChatDelivered.Parse(frame.Body);
                    Log($"CHAT({chat.Scope}) {chat.From}->{chat.To}: {chat.Text}");
                    break;
                }

                case Opcode.EnterWorldResult:
                case Opcode.CharacterList:
                case Opcode.LoginResult:
                case Opcode.StatUpdate:
                case Opcode.InventoryUpdate:
                    break;

                default:
                    Log($"UNKNOWN opcode={frame.Opcode}");
                    break;
            }
        }

        await Task.CompletedTask;
    }

    private async Task<FrameMessage?> WaitForAsync(Opcode opcode, CancellationToken ct, TimeSpan? timeout = null)
    {
        var deadline = DateTime.UtcNow.Add(timeout ?? TimeSpan.FromSeconds(5));
        while (DateTime.UtcNow < deadline)
        {
            if (!_inbox.Reader.TryRead(out var frame))
            {
                await Task.Delay(10, ct);
                continue;
            }

            _received++;
            if (frame.Opcode == opcode)
            {
                return frame;
            }

            if (frame.Opcode == Opcode.ErrorResult)
            {
                var error = ErrorResult.Parse(frame.Body);
                _errors++;
                Log($"ERROR {error.Code} {error.Message} (related={error.RelatedOpcode})");
                return null;
            }
        }

        return null;
    }

    private async Task<LoginResult?> LoginAsync(CancellationToken ct)
    {
        await SendAsync(Opcode.Login, new LoginRequest(_account, _options.Password, string.Empty).Encode(), ct);
        var frame = await WaitForAsync(Opcode.LoginResult, ct);
        return frame is null ? null : LoginResult.Parse(frame.Value.Body);
    }

    private async Task<LoginResult?> TicketLoginAsync(string ticket, CancellationToken ct)
    {
        await SendAsync(Opcode.TicketLogin, new TicketLoginRequest(ticket, string.Empty).Encode(), ct);
        var frame = await WaitForAsync(Opcode.LoginResult, ct);
        return frame is null ? null : LoginResult.Parse(frame.Value.Body);
    }

    private async Task<CharacterListResponse?> ListCharactersAsync(CancellationToken ct)
    {
        await SendAsync(Opcode.CreateCharacter, Array.Empty<byte>(), ct);
        var frame = await WaitForAsync(Opcode.CharacterList, ct);
        return frame is null ? null : CharacterListResponse.Parse(frame.Value.Body);
    }

    private async Task<CharacterListResponse?> CreateCharacterAsync(CancellationToken ct)
    {
        await SendAsync(Opcode.CreateCharacter, new CreateCharacterRequest(_characterName, 0).Encode(), ct);
        var frame = await WaitForAsync(Opcode.CharacterList, ct);
        if (frame is null)
        {
            return null;
        }

        var result = CharacterListResponse.Parse(frame.Value.Body);
        if (result.Code != ErrorCode.None)
        {
            Log($"CHARACTER create rejected: {result.Notice} ({result.Code})");
            return result;
        }

        return result;
    }

    private async Task<EnterWorldResult?> EnterWorldAsync(long characterId, CancellationToken ct)
    {
        await SendAsync(Opcode.EnterWorld, new EnterWorldRequest(characterId, _options.Channel).Encode(), ct);
        var frame = await WaitForAsync(Opcode.EnterWorldResult, ct);
        return frame is null ? null : EnterWorldResult.Parse(frame.Value.Body);
    }

    private async Task SendAsync(Opcode opcode, byte[] body, CancellationToken ct)
    {
        if (_connection is null)
        {
            return;
        }

        await _connection.SendFrameAsync(FrameCodec.Encode(opcode, body), ct);
        _sent++;
    }

    public async Task CloseAsync()
    {
        if (_connection is not null)
        {
            await _connection.DisposeAsync();
        }
    }
}

internal static class Program
{
    private static async Task<int> Main(string[] args)
    {
        var options = SimOptions.Parse(args);
        if (options.Scenario == "two")
        {
            // 두 클라이언트 동시접속 E2E(개발표준 v1.1 §13) — A·B를 순서대로 조율해야 하므로
            // 일반 부하 루프 대신 전용 러너를 쓴다.
            using var twoCts = new CancellationTokenSource(TimeSpan.FromSeconds(options.Seconds + 120));
            return await TwoClientScenario.RunAsync(options, twoCts.Token);
        }

        if (options.Scenario == "full" && options.Clients < 2)
        {
            options = options.WithClients(2);
        }
        Console.WriteLine($"RedmoonM.ClientSim → {(options.WebSocket ? "ws" : "tcp")} {options.Host}:{(options.WebSocket ? options.WsPort : options.Port)} " +
                          $"clients={options.Clients} seconds={options.Seconds}");

        var deadline = DateTimeOffset.UtcNow.AddSeconds(options.Seconds);
        using var cts = new CancellationTokenSource(TimeSpan.FromSeconds(options.Seconds + 30));
        var clients = new List<SimClient>(options.Clients);
        var tasks = new List<Task>(options.Clients);

        for (var i = 1; i <= options.Clients; i++)
        {
            var client = new SimClient(options, i);
            clients.Add(client);
            var index = i;
            tasks.Add(Task.Run(async () =>
            {
                try
                {
                    await client.RunAsync(deadline, cts.Token);
                }
                catch (OperationCanceledException)
                {
                    // time budget reached
                }
                catch (Exception ex)
                {
                    var detail = ex.InnerException is null ? string.Empty : $" / 내부: {ex.InnerException.GetType().Name}: {ex.InnerException.Message}";
                    Console.WriteLine($"[client {index}] FAILED {ex.GetType().Name}: {ex.Message}{detail}");
                }
                finally
                {
                    await client.CloseAsync();
                }
            }, CancellationToken.None));

            // Spread connection attempts so a 50-client burst does not hit accept backlog at once.
            if (options.Clients > 1)
            {
                await Task.Delay(20);
            }
        }

        var started = Stopwatch.StartNew();
        await Task.WhenAll(tasks);
        started.Stop();

        foreach (var client in clients)
        {
            Console.WriteLine(client.Summary);
        }

        var ok = clients.Count(c => c.Success);
        Console.WriteLine($"RESULT ok={ok}/{clients.Count} elapsed={started.Elapsed.TotalSeconds:0.0}s mode={(options.WebSocket ? "websocket" : "tcp")}");
        return ok == clients.Count ? 0 : 1;
    }
}
