using RedmoonM.Server;
using System.Net.WebSockets;
using System.Threading.Channels;

namespace RedmoonM.Host;

/// <summary>The same framed protocol carried over a WebSocket binary message stream.</summary>
public sealed class WebSocketTransport : ISessionTransport
{
    private readonly WebSocket _socket;
    private readonly Channel<byte[]> _outbox = Channel.CreateBounded<byte[]>(new BoundedChannelOptions(1024)
    {
        SingleReader = true,
        SingleWriter = false,
        FullMode = BoundedChannelFullMode.DropOldest,
    });

    private int _closed;

    public WebSocketTransport(WebSocket socket, string remoteEndPoint)
    {
        _socket = socket;
        RemoteEndPoint = remoteEndPoint;
        _ = Task.Run(WriteLoopAsync);
    }

    public string RemoteEndPoint { get; }

    public ValueTask SendFrameAsync(ReadOnlyMemory<byte> frame, CancellationToken cancellationToken = default)
    {
        if (Volatile.Read(ref _closed) == 0)
        {
            _outbox.Writer.TryWrite(frame.ToArray());
        }

        return ValueTask.CompletedTask;
    }

    public void Close(string reason)
    {
        if (Interlocked.Exchange(ref _closed, 1) != 0)
        {
            return;
        }

        _outbox.Writer.TryComplete();
    }

    private async Task WriteLoopAsync()
    {
        try
        {
            await foreach (var frame in _outbox.Reader.ReadAllAsync())
            {
                if (_socket.State != WebSocketState.Open)
                {
                    break;
                }

                await _socket.SendAsync(frame, WebSocketMessageType.Binary, true, CancellationToken.None);
            }

            if (_socket.State == WebSocketState.Open)
            {
                await _socket.CloseAsync(WebSocketCloseStatus.NormalClosure, "bye", CancellationToken.None);
            }
        }
        catch (Exception)
        {
            // peer gone
        }
    }
}
