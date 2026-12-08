using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using RedmoonM.Server;

namespace RedmoonM.Host;

/// <summary>
/// Transport-independent message pump: turns frames into game core calls and replies.
/// Both the TCP listener and the WebSocket endpoint use this same pipeline.
/// </summary>
public sealed class ClientLink
{
    private readonly GameCore _core;
    private readonly ISessionTransport _transport;
    private readonly ILogger _logger;
    private readonly FrameDecoder _decoder = new();

    public ClientLink(GameCore core, ISessionTransport transport, ILogger logger)
    {
        _core = core;
        _transport = transport;
        _logger = logger;
    }

    public GameSession? Session { get; private set; }

    public async Task OnDataAsync(ReadOnlyMemory<byte> data, CancellationToken cancellationToken)
    {
        _core.Metrics.FrameReceived();
        _decoder.Feed(data.Span);

        while (_decoder.TryRead(out var frame))
        {
            try
            {
                await HandleAsync(frame, cancellationToken);
            }
            catch (ProtocolException ex)
            {
                _core.Metrics.Error();
                _logger.LogWarning("malformed {Opcode} frame from {Remote}: {Message}", frame.Opcode, _transport.RemoteEndPoint, ex.Message);
                await ReplyAsync(Opcode.ErrorResult,
                    new ErrorResult(ErrorCode.BadRequest, "잘못된 패킷 형식입니다", frame.Opcode).Encode(), cancellationToken);
            }
            catch (Exception ex)
            {
                _core.Metrics.Error();
                _logger.LogError(ex, "handler failed for {Opcode} from {Remote}", frame.Opcode, _transport.RemoteEndPoint);
                await ReplyAsync(Opcode.ErrorResult,
                    new ErrorResult(ErrorCode.InternalError, "서버 내부 오류입니다", frame.Opcode).Encode(), cancellationToken);
            }
        }

        if (_decoder.IsFaulted)
        {
            _core.Metrics.Error();
            _logger.LogWarning("dropping {Remote}: {Error}", _transport.RemoteEndPoint, _decoder.LastError);
            _transport.Close($"프로토콜 오류: {_decoder.LastError}");
        }
    }

    private async Task HandleAsync(FrameMessage frame, CancellationToken cancellationToken)
    {
        switch (frame.Opcode)
        {
            case Opcode.Login:
            {
                var request = LoginRequest.Parse(frame.Body);
                var result = await _core.LoginAsync(request, _transport, cancellationToken);
                if (result.Success)
                {
                    Session = _core.FindSessionByToken(result.SessionToken);
                }

                await ReplyAsync(Opcode.LoginResult, result.Encode(), cancellationToken);
                break;
            }

            case Opcode.CreateCharacter:
            {
                if (!RequireSession(Opcode.CreateCharacter, out var session))
                {
                    return;
                }

                // Empty body = "show me my characters"; a name means "create one".
                var request = frame.Body.Length == 0
                    ? new CreateCharacterRequest(string.Empty, 0)
                    : CreateCharacterRequest.Parse(frame.Body);
                var result = await _core.CreateCharacterAsync(session!, request, cancellationToken);
                await ReplyAsync(Opcode.CharacterList, result.Encode(), cancellationToken);
                break;
            }

            case Opcode.EnterWorld:
            {
                if (!RequireSession(Opcode.EnterWorld, out var session))
                {
                    return;
                }

                var result = await _core.EnterWorldAsync(session!, EnterWorldRequest.Parse(frame.Body), cancellationToken);
                await ReplyAsync(Opcode.EnterWorldResult, result.Encode(), cancellationToken);
                break;
            }

            case Opcode.Move:
            {
                if (!RequireSession(Opcode.Move, out var session))
                {
                    return;
                }

                _core.ValidateMove(session!, MoveRequest.Parse(frame.Body));
                break;
            }

            case Opcode.Attack:
            {
                if (!RequireSession(Opcode.Attack, out var session))
                {
                    return;
                }

                await _core.AttackAsync(session!, AttackRequest.Parse(frame.Body), cancellationToken);
                break;
            }

            case Opcode.Chat:
            {
                if (!RequireSession(Opcode.Chat, out var session))
                {
                    return;
                }

                _core.Chat(session!, ChatRequest.Parse(frame.Body));
                break;
            }

            case Opcode.Ping:
            {
                if (!RequireSession(Opcode.Ping, out var session))
                {
                    return;
                }

                _core.Ping(session!, PingRequest.Parse(frame.Body));
                break;
            }

            default:
                await ReplyAsync(Opcode.ErrorResult,
                    new ErrorResult(ErrorCode.NotImplemented, "지원하지 않는 요청입니다", frame.Opcode).Encode(), cancellationToken);
                break;
        }
    }

    private bool RequireSession(Opcode opcode, out GameSession? session)
    {
        session = Session;
        if (session is not null && !session.IsClosed)
        {
            return true;
        }

        _ = ReplyAsync(Opcode.ErrorResult, new ErrorResult(ErrorCode.SessionExpired, "먼저 로그인해 주세요", opcode).Encode(), CancellationToken.None);
        return false;
    }

    private async Task ReplyAsync(Opcode opcode, byte[] body, CancellationToken cancellationToken)
    {
        await _transport.SendFrameAsync(FrameCodec.Encode(opcode, body), cancellationToken);
        _core.Metrics.FrameSent();
    }
}
