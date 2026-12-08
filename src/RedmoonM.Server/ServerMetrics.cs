namespace RedmoonM.Server;

/// <summary>One point of the dashboard graph (one per second, five minutes retained).</summary>
public sealed record MetricSample(long TimestampUnixMs, int Connections, int OnlinePlayers, double Tps, double TickMs);

/// <summary>Process-wide counters and the rolling samples the manager dashboard polls.</summary>
public sealed class ServerMetrics
{
    public const int HistorySeconds = 300;

    private readonly object _gate = new();
    private readonly Queue<MetricSample> _samples = new();
    private readonly List<double> _recentTickMs = new();

    private long _windowStartMs = NowMs();
    private int _ticksInWindow;
    private double _tickMsInWindow;

    public long TotalConnections;
    public long TotalFramesIn;
    public long TotalFramesOut;
    public long TotalErrors;
    public long TotalLogins;
    public long TotalDisconnects;

    public int CurrentConnections;
    public int OnlinePlayers;

    /// <summary>World snapshots sent (10 Hz per player).</summary>
    public long TotalSnapshots;

    /// <summary>Sessions resumed with a reconnect token inside the grace window.</summary>
    public long TotalReconnects;

    /// <summary>Frames rejected for protocol errors (malformed body, bad opcode).</summary>
    public long TotalPacketErrors;

    public long TickCount;
    public double LastTickMs;
    public double AverageTickMs;
    public double Tps;

    public static long NowMs() => DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();

    public void ConnectionOpened()
    {
        Interlocked.Increment(ref TotalConnections);
        Interlocked.Increment(ref CurrentConnections);
    }

    public void ConnectionClosed()
    {
        Interlocked.Decrement(ref CurrentConnections);
        Interlocked.Increment(ref TotalDisconnects);
    }

    public void FrameReceived() => Interlocked.Increment(ref TotalFramesIn);

    public void FrameSent() => Interlocked.Increment(ref TotalFramesOut);

    public void Error() => Interlocked.Increment(ref TotalErrors);

    public void Login() => Interlocked.Increment(ref TotalLogins);

    public void SnapshotSent() => Interlocked.Increment(ref TotalSnapshots);

    public void Reconnect() => Interlocked.Increment(ref TotalReconnects);

    public void PacketError() => Interlocked.Increment(ref TotalPacketErrors);

    /// <summary>Called once per simulation tick; rolls a sample every second.</summary>
    public void RecordTick(double elapsedMs)
    {
        lock (_gate)
        {
            TickCount++;
            LastTickMs = elapsedMs;
            _ticksInWindow++;
            _tickMsInWindow += elapsedMs;

            var now = NowMs();
            var span = now - _windowStartMs;
            if (span < 1000)
            {
                return;
            }

            Tps = Math.Round(_ticksInWindow * 1000.0 / span, 2);
            var avg = Math.Round(_tickMsInWindow / Math.Max(1, _ticksInWindow), 3);
            AverageTickMs = avg;

            _recentTickMs.Add(avg);
            if (_recentTickMs.Count > HistorySeconds)
            {
                _recentTickMs.RemoveAt(0);
            }

            _samples.Enqueue(new MetricSample(now, CurrentConnections, OnlinePlayers, Tps, avg));
            while (_samples.Count > HistorySeconds)
            {
                _samples.Dequeue();
            }

            _windowStartMs = now;
            _ticksInWindow = 0;
            _tickMsInWindow = 0;
        }
    }

    public IReadOnlyList<MetricSample> History()
    {
        lock (_gate)
        {
            return _samples.ToArray();
        }
    }
}
