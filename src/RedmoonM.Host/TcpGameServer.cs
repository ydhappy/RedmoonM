using System.Net;
using System.Net.Sockets;
using RedmoonM.Server;

namespace RedmoonM.Host;

/// <summary>Accepts TCP clients on the configured port and feeds them through <see cref="ClientLink"/>.</summary>
public sealed class TcpGameServer : BackgroundService
{
    private readonly GameCore _core;
    private readonly ServerOptions _options;
    private readonly ILogger<TcpGameServer> _logger;

    public TcpGameServer(GameCore core, ServerOptions options, ILogger<TcpGameServer> logger)
    {
        _core = core;
        _options = options;
        _logger = logger;
    }

    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        var address = IPAddress.Parse(_options.BindAddress);
        var listener = new TcpListener(address, _options.Port);
        listener.Start(512);
        _logger.LogInformation("TCP game listener on {Address}:{Port} ({ServerName} v{Version})",
            _options.BindAddress, _options.Port, _options.ServerName, _options.Version);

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
        _core.Metrics.ConnectionOpened();
        var link = new ClientLink(_core, transport, _logger);
        _logger.LogInformation("client connected {Remote} (connections={Connections})",
            transport.RemoteEndPoint, _core.Metrics.CurrentConnections);

        var buffer = new byte[8192];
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
            _logger.LogDebug(ex, "connection ended {Remote}", transport.RemoteEndPoint);
        }
        finally
        {
            if (link.Session is not null)
            {
                _core.OnTransportClosed(link.Session, transport);
            }

            transport.Abort();
            _core.Metrics.ConnectionClosed();
            _logger.LogInformation("client disconnected {Remote} (connections={Connections})",
                transport.RemoteEndPoint, _core.Metrics.CurrentConnections);
        }
    }
}
