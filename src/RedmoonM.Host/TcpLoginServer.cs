using System.Net;
using System.Net.Sockets;
using RedmoonM.Server;
using RedmoonM.Server.Auth;

namespace RedmoonM.Host;

/// <summary>
/// The login server: a second TCP listener (default 5554) that authenticates accounts and hands out
/// one-time game tickets. It shares the frame codec with the game server but nothing else.
/// </summary>
public sealed class TcpLoginServer : BackgroundService
{
    private readonly AuthService _auth;
    private readonly ServerOptions _options;
    private readonly ILogger<TcpLoginServer> _logger;

    public TcpLoginServer(AuthService auth, ServerOptions options, ILogger<TcpLoginServer> logger)
    {
        _auth = auth;
        _options = options;
        _logger = logger;
    }

    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        if (!_options.LoginServerEnabled)
        {
            _logger.LogInformation("login listener disabled by configuration");
            return;
        }

        var address = IPAddress.Parse(_options.BindAddress);
        var listener = new TcpListener(address, _options.LoginPort);
        listener.Start(128);
        _logger.LogInformation("TCP login listener on {Address}:{Port}", _options.BindAddress, _options.LoginPort);

        try
        {
            while (!stoppingToken.IsCancellationRequested)
            {
                TcpClient client;
                try
                {
                    client = await listener.AcceptTcpClientAsync(stoppingToken);
                }
                catch (OperationCanceledException)
                {
                    break;
                }

                _ = HandleClientAsync(client, stoppingToken);
            }
        }
        finally
        {
            listener.Stop();
        }
    }

    private async Task HandleClientAsync(TcpClient client, CancellationToken stoppingToken)
    {
        var transport = new TcpSessionTransport(client);
        var link = new LoginLink(_auth, transport, _logger);
        _logger.LogInformation("login client connected {Remote}", transport.RemoteEndPoint);

        var buffer = new byte[4096];
        try
        {
            while (!stoppingToken.IsCancellationRequested)
            {
                var read = await client.GetStream().ReadAsync(buffer, stoppingToken);
                if (read <= 0)
                {
                    break;
                }

                await link.OnDataAsync(buffer.AsMemory(0, read), stoppingToken);
            }
        }
        catch (OperationCanceledException)
        {
            // shutting down
        }
        catch (Exception ex)
        {
            _logger.LogDebug(ex, "login connection ended {Remote}", transport.RemoteEndPoint);
        }
        finally
        {
            transport.Abort();
            _logger.LogInformation("login client disconnected {Remote}", transport.RemoteEndPoint);
        }
    }
}
