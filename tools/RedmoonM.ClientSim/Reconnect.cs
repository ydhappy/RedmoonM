using System.Diagnostics;
using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;

namespace RedmoonM.ClientSim;

/// <summary>
/// 재접속 회귀 시나리오: 로그인·입장 후 소켓을 끊고 세션 토큰으로 다시 붙는다. 매 재접속마다
/// WorldSnapshot 이 빨리 도착하고 Move 가 서버에 반영되어야 한다(라이브 서버에서 보고된 두 결함).
/// 연결마다 디코더를 하나만 쓴다 — 호출마다 새 디코더를 만들면 프레임이 조각나 도착할 때
/// 로그인 응답 이후 패킷을 잃어버려 "로그인은 되는데 스냅샷이 없음" 증상이 재현된다.
/// </summary>
internal sealed partial class SimClient
{
    /// <summary>한 연결의 프레임 디코더를 유지하며 원하는 오퍼코드까지 읽는다.</summary>
    private sealed class FrameStream
    {
        private readonly ISimConnection _transport;
        private readonly FrameDecoder _decoder = new();
        private readonly byte[] _buffer = new byte[16 * 1024];

        public FrameStream(ISimConnection transport) => _transport = transport;

        public ISimConnection Transport => _transport;

        public async Task<FrameMessage?> WaitForAsync(Opcode opcode, TimeSpan timeout, CancellationToken ct,
            bool respawnWhenDead = false, Action<string>? log = null)
        {
            var deadline = DateTime.UtcNow.Add(timeout);
            while (DateTime.UtcNow < deadline)
            {
                while (_decoder.TryRead(out var frame))
                {
                    if (frame.Opcode == opcode)
                    {
                        return frame;
                    }

                    if (frame.Opcode == Opcode.ErrorResult)
                    {
                        var error = ErrorResult.Parse(frame.Body);
                        if (error.Code is not (ErrorCode.None or ErrorCode.DuplicateLogin))
                        {
                            log?.Invoke($"  (error {error.Code}: {error.Message})");
                        }
                    }
                    else if (frame.Opcode == Opcode.DeathNotice && respawnWhenDead)
                    {
                        log?.Invoke("  (쓰러짐 → 부활 요청)");
                        await _transport.SendFrameAsync(FrameCodec.Encode(Opcode.Respawn, Array.Empty<byte>()), ct);
                    }
                }

                using var timeoutCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
                timeoutCts.CancelAfter(deadline - DateTime.UtcNow);
                int read;
                try
                {
                    read = await ReadSomeAsync(_transport, _buffer, timeoutCts.Token);
                }
                catch (OperationCanceledException)
                {
                    return null;
                }

                if (read <= 0)
                {
                    return null;
                }

                _decoder.Feed(_buffer.AsSpan(0, read));
            }

            return null;
        }

        public Task<FrameMessage?> SnapshotAsync(TimeSpan timeout, CancellationToken ct, bool respawnWhenDead = false, Action<string>? log = null) =>
            WaitForAsync(Opcode.WorldSnapshot, timeout, ct, respawnWhenDead, log);

        /// <summary>
        /// 목표 좌표까지 8타일 이내 단위로 나눠 이동하고, 각 단계가 스냅샷에 반영되는지 확인한다.
        /// 이동 요청은 최대 8타일까지만 허용되므로(서버 TryMove) 먼 목표는 여러 번 나눠 보낸다.
        /// 죽어 있으면 부활을 요청하고 다시 시도한다.
        /// </summary>
        public async Task<bool> MoveAsync(int x, int y, TimeSpan timeout, CancellationToken ct, Action<string>? log)
        {
            var deadline = DateTime.UtcNow.Add(timeout);
            while (DateTime.UtcNow < deadline)
            {
                var frame = await SnapshotAsync(deadline - DateTime.UtcNow, ct, respawnWhenDead: true, log);
                if (frame is null)
                {
                    return false;
                }

                var snapshot = WorldSnapshot.Parse(frame.Value.Body);
                if (snapshot.Hp <= 0)
                {
                    // 죽어 있으면 부활을 직접 요청한다(자동 부활 5초를 기다리지 않는다).
                    await _transport.SendFrameAsync(FrameCodec.Encode(Opcode.Respawn, Array.Empty<byte>()), ct);
                    await Task.Delay(400, ct);
                    continue;
                }

                if (snapshot.X == x && snapshot.Y == y)
                {
                    return true;
                }

                var stepX = snapshot.X + Math.Clamp(x - snapshot.X, -8, 8);
                var stepY = snapshot.Y + Math.Clamp(y - snapshot.Y, -8, 8);
                await _transport.SendFrameAsync(FrameCodec.Encode(Opcode.Move, new MoveRequest(stepX, stepY, 1).Encode()), ct);

                var until = DateTime.UtcNow.Add(TimeSpan.FromSeconds(1.5));
                while (DateTime.UtcNow < until)
                {
                    var next = await SnapshotAsync(until - DateTime.UtcNow, ct, respawnWhenDead: true, log);
                    if (next is null)
                    {
                        break;
                    }

                    var moved = WorldSnapshot.Parse(next.Value.Body);
                    if (moved.Hp <= 0)
                    {
                        break;
                    }

                    if (moved.X == stepX && moved.Y == stepY)
                    {
                        break;
                    }
                }
            }

            // 마지막 확인
            var last = await SnapshotAsync(TimeSpan.FromSeconds(1), ct, respawnWhenDead: true, log);
            if (last is null)
            {
                return false;
            }

            var final = WorldSnapshot.Parse(last.Value.Body);
            return final.Hp > 0 && final.X == x && final.Y == y;
        }
    }

    private async Task RunReconnectScenarioAsync(CancellationToken ct)
    {
        var cycles = _options.Reconnects;
        var failures = 0;
        long characterId = 0;
        string? resumeToken = null;
        var firstSnapshotMs = new List<double>();

        for (var cycle = 1; cycle <= cycles; cycle++)
        {
            var transport = _options.WebSocket
                ? (ISimConnection)new WebSocketSimConnection(_options.Host, _options.WsPort, _options.Url)
                : new TcpSimConnection(_options.Host, _options.Port);
            var stream = new FrameStream(transport);

            try
            {
                await transport.ConnectAsync(ct);
                if (cycle == 1)
                {
                    Log($"RECONNECT cycle 1: fresh login via {(_options.WebSocket ? "wss" : "tcp")}");
                    var ticket = _options.UseLoginServer ? await ObtainTicketAsync(ct) : null;
                    var login = ticket is not null
                        ? await HandshakeLoginAsync(stream, new TicketLoginRequest(ticket, string.Empty), Opcode.TicketLogin, ct)
                        : await HandshakeLoginAsync(stream, new LoginRequest(_account, _options.Password, string.Empty), Opcode.Login, ct);
                    if (login is null || !login.Success)
                    {
                        Log($"RECONNECT login failed: {login?.Message}");
                        failures++;
                        break;
                    }

                    resumeToken = login.SessionToken;
                    characterId = login.CharacterCount == 0
                        ? await CreateCharacterDirectAsync(stream, ct)
                        : await FirstCharacterDirectAsync(stream, ct);

                    if (characterId <= 0)
                    {
                        Log("RECONNECT character setup failed");
                        failures++;
                        break;
                    }
                }
                else
                {
                    var login = await HandshakeLoginAsync(stream,
                        new LoginRequest(_account, string.Empty, resumeToken ?? string.Empty), Opcode.Login, ct);
                    if (login is null || !login.Success)
                    {
                        Log($"RECONNECT cycle {cycle}: resume failed: {login?.Message}");
                        failures++;
                        break;
                    }

                    resumeToken = login.SessionToken;
                }

                var stopwatch = Stopwatch.StartNew();
                var enter = await HandshakeEnterAsync(stream, characterId, ct);
                if (enter is null || !enter.Success)
                {
                    Log($"RECONNECT cycle {cycle}: EnterWorld failed: {enter?.Message}");
                    failures++;
                    break;
                }

                var snapshot = await stream.SnapshotAsync(TimeSpan.FromSeconds(6), ct, respawnWhenDead: true, Log);
                stopwatch.Stop();
                if (snapshot is null)
                {
                    Log($"RECONNECT cycle {cycle}: no snapshot within 6s (entity={enter.EntityId})");
                    failures++;
                    break;
                }

                var parsed = WorldSnapshot.Parse(snapshot.Value.Body);
                firstSnapshotMs.Add(stopwatch.Elapsed.TotalMilliseconds);

                // 스폰 지대(지도 중앙)는 몬스터가 몰려 있어, 재접속 검증은 안전한 모서리에서 한다.
                // 모서리로 옮겨 두면 접속이 끊긴 사이 몬스터에게 맞아 죽는 잡음이 사라진다.
                var targetX = cycle % 2 == 1 ? 0 : 1;
                var targetY = cycle % 2 == 1 ? 0 : 1;
                var moved = await stream.MoveAsync(targetX, targetY, TimeSpan.FromSeconds(12), ct, Log);
                if (!moved)
                {
                    Log($"RECONNECT cycle {cycle}: move not reflected (wanted {targetX},{targetY})");
                    failures++;
                    break;
                }

                Log($"RECONNECT cycle {cycle}/{cycles}: snapshot {stopwatch.Elapsed.TotalMilliseconds:0}ms entity={parsed.SelfEntityId} pos={parsed.X},{parsed.Y} -> move {targetX},{targetY} ok");
            }
            catch (Exception ex)
            {
                Log($"RECONNECT cycle {cycle}: {ex.GetType().Name}: {ex.Message}");
                failures++;
                break;
            }
            finally
            {
                await transport.DisposeAsync();
                // Give the server a moment to notice the drop before resuming (real disconnect).
                await Task.Delay(150, ct);
            }
        }

        var average = firstSnapshotMs.Count == 0 ? -1 : Math.Round(firstSnapshotMs.Average(), 1);
        Log($"RECONNECT DONE cycles={cycles} ok={firstSnapshotMs.Count} failures={failures} avgFirstSnapshot={average}ms");
        Success = failures == 0 && firstSnapshotMs.Count == cycles;
    }

    private async Task<LoginResult?> HandshakeLoginAsync(FrameStream stream, object request, Opcode opcode, CancellationToken ct)
    {
        var body = request switch
        {
            LoginRequest login => login.Encode(),
            TicketLoginRequest ticket => ticket.Encode(),
            _ => Array.Empty<byte>(),
        };

        await stream.Transport.SendFrameAsync(FrameCodec.Encode(opcode, body), ct);
        var frame = await stream.WaitForAsync(Opcode.LoginResult, TimeSpan.FromSeconds(5), ct, log: Log);
        return frame is null ? null : LoginResult.Parse(frame.Value.Body);
    }

    private async Task<long> CreateCharacterDirectAsync(FrameStream stream, CancellationToken ct)
    {
        await stream.Transport.SendFrameAsync(FrameCodec.Encode(Opcode.CreateCharacter,
            new CreateCharacterRequest(_characterName, 0).Encode()), ct);
        var frame = await stream.WaitForAsync(Opcode.CharacterList, TimeSpan.FromSeconds(5), ct, log: Log);
        if (frame is null)
        {
            return 0;
        }

        var list = CharacterListResponse.Parse(frame.Value.Body);
        return list.Characters.FirstOrDefault()?.Id ?? 0;
    }

    private async Task<long> FirstCharacterDirectAsync(FrameStream stream, CancellationToken ct)
    {
        await stream.Transport.SendFrameAsync(FrameCodec.Encode(Opcode.CreateCharacter, Array.Empty<byte>()), ct);
        var frame = await stream.WaitForAsync(Opcode.CharacterList, TimeSpan.FromSeconds(5), ct, log: Log);
        return frame is null ? 0 : CharacterListResponse.Parse(frame.Value.Body).Characters.FirstOrDefault()?.Id ?? 0;
    }

    private async Task<EnterWorldResult?> HandshakeEnterAsync(FrameStream stream, long characterId, CancellationToken ct)
    {
        await stream.Transport.SendFrameAsync(FrameCodec.Encode(Opcode.EnterWorld,
            new EnterWorldRequest(characterId, _options.Channel).Encode()), ct);
        var frame = await stream.WaitForAsync(Opcode.EnterWorldResult, TimeSpan.FromSeconds(5), ct, log: Log);
        return frame is null ? null : EnterWorldResult.Parse(frame.Value.Body);
    }

    /// <summary>Reads whatever the transport exposes through its ReceiveAsync without the shared inbox.</summary>
    private static async Task<int> ReadSomeAsync(ISimConnection transport, byte[] buffer, CancellationToken ct)
    {
        if (transport is TcpSimConnection tcp)
        {
            return await tcp.ReadAsync(buffer, ct);
        }

        if (transport is WebSocketSimConnection ws)
        {
            return await ws.ReadAsync(buffer, ct);
        }

        return 0;
    }
}
