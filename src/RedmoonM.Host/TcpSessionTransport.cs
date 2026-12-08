using RedmoonM.Server;
using System.Net;
using System.Net.Sockets;
using System.Threading.Channels;

namespace RedmoonM.Host;

/// <summary>Length-prefixed binary frames over a raw TCP socket.</summary>
public sealed class TcpSessionTransport : ISessionTransport
{
    private readonly TcpClient _client;
    private readonly NetworkStream _stream;
    private readonly Channel<byte[]> _outbox = Channel.CreateBounded<byte[]>(new BoundedChannelOptions(1024)
    {
        SingleReader = true,
        SingleWriter = false,
        FullMode = BoundedChannelFullMode.DropOldest,
    });

    private int _closed;

    public TcpSessionTransport(TcpClient client)
    {
        _client = client;
        _client.NoDelay = true;
        _stream = client.GetStream();
        RemoteEndPoint = client.Client.RemoteEndPoint?.ToString() ?? "unknown";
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
        // The writer shuts the socket down after draining, which unblocks the reader.
        _ = Task.Run(async () =>
        {
            await Task.Delay(50);
            try
            {
                _client.Client.Shutdown(SocketShutdown.Both);
            }
            catch (Exception)
            {
                // already gone
            }
        });
    }

    public void Abort()
    {
        Interlocked.Exchange(ref _closed, 1);
        _outbox.Writer.TryComplete();
        try
        {
            _client.Close();
        }
        catch (Exception)
        {
            // already gone
        }
    }

    private async Task WriteLoopAsync()
    {
        try
        {
            await foreach (var frame in _outbox.Reader.ReadAllAsync())
            {
                await _stream.WriteAsync(frame);
            }

            await _stream.FlushAsync();
        }
        catch (Exception)
        {
            // peer disconnected mid-write
        }
        finally
        {
            try
            {
                _client.Client.Shutdown(SocketShutdown.Both);
            }
            catch (Exception)
            {
                // already gone
            }

            try
            {
                _client.Close();
            }
            catch (Exception)
            {
                // already gone
            }
        }
    }
}
