using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using RedmoonM.Server;
using RedmoonM.Server.Auth;

namespace RedmoonM.Host;

/// <summary>
/// Message pump for the login listener (5554). It only handles account authentication and ticket
/// issuing; nothing here touches the world or a character.
/// </summary>
public sealed class LoginLink
{
    private readonly AuthService _auth;
    private readonly ISessionTransport _transport;
    private readonly ILogger _logger;
    private readonly FrameDecoder _decoder = new();

    public LoginLink(AuthService auth, ISessionTransport transport, ILogger logger)
    {
        _auth = auth;
        _transport = transport;
        _logger = logger;
    }

    public int ServerId { get; init; } = 1;

    public async Task OnDataAsync(ReadOnlyMemory<byte> data, CancellationToken cancellationToken)
    {
        _decoder.Feed(data.Span);

        while (_decoder.TryRead(out var frame))
        {
            try
            {
                await HandleAsync(frame, cancellationToken);
            }
            catch (ProtocolException ex)
            {
                _logger.LogWarning("login: malformed {Opcode} from {Remote}: {Message}", frame.Opcode, _transport.RemoteEndPoint, ex.Message);
                await ReplyAsync(Opcode.ErrorResult, new ErrorResult(ErrorCode.BadRequest, "잘못된 패킷 형식입니다", frame.Opcode).Encode(), cancellationToken);
            }
            catch (Exception ex)
            {
                _logger.LogError(ex, "login: handler failed for {Opcode} from {Remote}", frame.Opcode, _transport.RemoteEndPoint);
                await ReplyAsync(Opcode.ErrorResult, new ErrorResult(ErrorCode.InternalError, "서버 내부 오류입니다", frame.Opcode).Encode(), cancellationToken);
            }
        }

        if (_decoder.IsFaulted)
        {
            _transport.Close($"프로토콜 오류: {_decoder.LastError}");
        }
    }

    private async Task HandleAsync(FrameMessage frame, CancellationToken cancellationToken)
    {
        switch (frame.Opcode)
        {
            case Opcode.AuthLogin:
            {
                var request = AuthLoginRequest.Parse(frame.Body);
                var result = await _auth.LoginAsync(request, cancellationToken);
                _logger.LogInformation("login-server auth account={Account} ok={Ok} code={Code}",
                    request.Account, result.Success, result.Code);
                await ReplyAsync(Opcode.AuthLoginResult, result.Encode(), cancellationToken);
                break;
            }

            case Opcode.AuthSelectServer:
            {
                var request = AuthSelectServerRequest.Parse(frame.Body);
                var result = _auth.SelectServer(request, request.ServerId <= 0 ? ServerId : request.ServerId);
                _logger.LogInformation("login-server ticket issued ok={Ok} code={Code}", result.Success, result.Code);
                await ReplyAsync(Opcode.AuthServerList, result.Encode(), cancellationToken);
                break;
            }

            default:
                await ReplyAsync(Opcode.ErrorResult,
                    new ErrorResult(ErrorCode.NotImplemented, "로그인 서버에서 지원하지 않는 요청입니다", frame.Opcode).Encode(),
                    cancellationToken);
                break;
        }
    }

    private async Task ReplyAsync(Opcode opcode, byte[] body, CancellationToken cancellationToken) =>
        await _transport.SendFrameAsync(FrameCodec.Encode(opcode, body), cancellationToken);
}
