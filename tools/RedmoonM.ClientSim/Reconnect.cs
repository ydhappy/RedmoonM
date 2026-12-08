using System.Diagnostics;
using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;

namespace RedmoonM.ClientSim;

/// <summary>
/// Reconnect regression scenario: logs in, enters the world, then repeatedly drops the socket and
/// resumes with the session token. After every resume it must receive a WorldSnapshot quickly and
/// its Move must be accepted — the two defects reported from the live server.
/// </summary>
internal sealed partial class SimClient
{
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
                ? (ISimConnection)new WebSocketSimConnection(_options.Host, _options.WsPort)
                : new TcpSimConnection(_options.Host, _options.Port);

            try
            {
                await transport.ConnectAsync(ct);
                if (cycle == 1)
                {
                    Log($"RECONNECT cycle 1: fresh login via {(_options.WebSocket ? "wss" : "tcp")}");
                    var ticket = _options.UseLoginServer ? await ObtainTicketAsync(ct) : null;
                    var login = ticket is not null
                        ? await HandshakeLoginAsync(transport, new TicketLoginRequest(ticket, string.Empty), Opcode.TicketLogin, ct)
                        : await HandshakeLoginAsync(transport, new LoginRequest(_account, _options.Password, string.Empty), Opcode.Login, ct);
                    if (login is null || !login.Success)
                    {
                        Log($"RECONNECT login failed: {login?.Message}");
                        failures++;
                        break;
                    }

                    resumeToken = login.SessionToken;
                    characterId = login.CharacterCount == 0
                        ? await CreateCharacterDirectAsync(transport, ct)
                        : await FirstCharacterDirectAsync(transport, ct);

                    if (characterId <= 0)
                    {
                        Log("RECONNECT character setup failed");
                        failures++;
                        break;
                    }
                }
                else
                {
                    var login = await HandshakeLoginAsync(transport,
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
                var enter = await HandshakeEnterAsync(transport, characterId, ct);
                if (enter is null || !enter.Success)
                {
                    Log($"RECONNECT cycle {cycle}: EnterWorld failed: {enter?.Message}");
                    failures++;
                    break;
                }

                var snapshot = await WaitForSnapshotAsync(transport, TimeSpan.FromSeconds(6), ct);
                stopwatch.Stop();
                if (snapshot is null)
                {
                    Log($"RECONNECT cycle {cycle}: no snapshot within 6s (entity={enter.EntityId})");
                    failures++;
                    break;
                }

                var parsed = WorldSnapshot.Parse(snapshot.Value.Body);
                firstSnapshotMs.Add(stopwatch.Elapsed.TotalMilliseconds);

                var targetX = parsed.X + 1;
                var targetY = parsed.Y + 1;
                await transport.SendFrameAsync(FrameCodec.Encode(Opcode.Move,
                    new MoveRequest(targetX, targetY, (ushort)cycle).Encode()), ct);
                var moved = await WaitForMoveAsync(transport, targetX, targetY, TimeSpan.FromSeconds(4), ct);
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

    private async Task<LoginResult?> HandshakeLoginAsync(ISimConnection transport, object request, Opcode opcode, CancellationToken ct)
    {
        var body = request switch
        {
            LoginRequest login => login.Encode(),
            TicketLoginRequest ticket => ticket.Encode(),
            _ => Array.Empty<byte>(),
        };

        await transport.SendFrameAsync(FrameCodec.Encode(opcode, body), ct);
        var frame = await WaitForFrameAsync(transport, Opcode.LoginResult, TimeSpan.FromSeconds(5), ct);
        return frame is null ? null : LoginResult.Parse(frame.Value.Body);
    }

    private async Task<long> CreateCharacterDirectAsync(ISimConnection transport, CancellationToken ct)
    {
        await transport.SendFrameAsync(FrameCodec.Encode(Opcode.CreateCharacter,
            new CreateCharacterRequest(_characterName, 0).Encode()), ct);
        var frame = await WaitForFrameAsync(transport, Opcode.CharacterList, TimeSpan.FromSeconds(5), ct);
        if (frame is null)
        {
            return 0;
        }

        var list = CharacterListResponse.Parse(frame.Value.Body);
        return list.Characters.FirstOrDefault()?.Id ?? 0;
    }

    private async Task<long> FirstCharacterDirectAsync(ISimConnection transport, CancellationToken ct)
    {
        await transport.SendFrameAsync(FrameCodec.Encode(Opcode.CreateCharacter, Array.Empty<byte>()), ct);
        var frame = await WaitForFrameAsync(transport, Opcode.CharacterList, TimeSpan.FromSeconds(5), ct);
        return frame is null ? 0 : CharacterListResponse.Parse(frame.Value.Body).Characters.FirstOrDefault()?.Id ?? 0;
    }

    private async Task<EnterWorldResult?> HandshakeEnterAsync(ISimConnection transport, long characterId, CancellationToken ct)
    {
        await transport.SendFrameAsync(FrameCodec.Encode(Opcode.EnterWorld,
            new EnterWorldRequest(characterId, _options.Channel).Encode()), ct);
        var frame = await WaitForFrameAsync(transport, Opcode.EnterWorldResult, TimeSpan.FromSeconds(5), ct);
        return frame is null ? null : EnterWorldResult.Parse(frame.Value.Body);
    }

    private static async Task<FrameMessage?> WaitForFrameAsync(ISimConnection transport, Opcode opcode, TimeSpan timeout, CancellationToken ct)
    {
        var deadline = DateTime.UtcNow.Add(timeout);
        var decoder = new FrameDecoder();
        var buffer = new byte[16 * 1024];

        while (DateTime.UtcNow < deadline)
        {
            using var timeoutCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            timeoutCts.CancelAfter(deadline - DateTime.UtcNow);
            try
            {
                var read = await ReadSomeAsync(transport, buffer, timeoutCts.Token);
                if (read <= 0)
                {
                    return null;
                }

                decoder.Feed(buffer.AsSpan(0, read));
            }
            catch (OperationCanceledException)
            {
                return null;
            }

            while (decoder.TryRead(out var frame))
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
                        // keep waiting for the expected reply, but surface protocol errors
                        Console.WriteLine($"  (error {error.Code}: {error.Message})");
                    }
                }
            }
        }

        return null;
    }

    private static async Task<FrameMessage?> WaitForSnapshotAsync(ISimConnection transport, TimeSpan timeout, CancellationToken ct) =>
        await WaitForFrameAsync(transport, Opcode.WorldSnapshot, timeout, ct);

    private static async Task<bool> WaitForMoveAsync(ISimConnection transport, int x, int y, TimeSpan timeout, CancellationToken ct)
    {
        var deadline = DateTime.UtcNow.Add(timeout);
        while (DateTime.UtcNow < deadline)
        {
            var frame = await WaitForSnapshotAsync(transport, deadline - DateTime.UtcNow, ct);
            if (frame is null)
            {
                return false;
            }

            var snapshot = WorldSnapshot.Parse(frame.Value.Body);
            if (snapshot.X == x && snapshot.Y == y)
            {
                return true;
            }
        }

        return false;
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
