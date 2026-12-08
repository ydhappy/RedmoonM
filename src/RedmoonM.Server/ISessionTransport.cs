namespace RedmoonM.Server;

/// <summary>How the game core reaches one connected client, independent of TCP or WebSocket.</summary>
public interface ISessionTransport
{
    string RemoteEndPoint { get; }

    /// <summary>Queues an already encoded frame; must not block the tick loop.</summary>
    ValueTask SendFrameAsync(ReadOnlyMemory<byte> frame, CancellationToken cancellationToken = default);

    /// <summary>Closes the connection after the queued frames drain.</summary>
    void Close(string reason);
}
