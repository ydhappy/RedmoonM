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

    // ---------------------------------------------------------------- AOI (SV-05)
    /// <summary>AOI 진입 델타로 보낸 엔티티 수 합계.</summary>
    public long TotalAoiEntered;

    /// <summary>AOI 이탈 델타로 보낸 엔티티 수 합계.</summary>
    public long TotalAoiLeft;

    /// <summary>마지막 스냅샷에 실린 엔티티 수와 그 인코딩 바이트(방송량 계측).</summary>
    public int LastAoiEntities;

    public int LastAoiBytes;

    /// <summary>AOI 적용 후 스냅샷 인코딩 바이트 합계(계측용).</summary>
    public long TotalAoiBytes;

    /// <summary>델타 페이로드가 전체 스냅샷보다 커서 델타를 생략하고 전체로 폴백한 횟수.</summary>
    public long TotalAoiDeltaSkipped;

    public void AoiEntered(int count) => Interlocked.Add(ref TotalAoiEntered, count);

    public void AoiLeft(int count) => Interlocked.Add(ref TotalAoiLeft, count);

    public void AoiDeltaSkipped() => Interlocked.Increment(ref TotalAoiDeltaSkipped);

    public void AoiSnapshotBytes(int entities, int bytes)
    {
        LastAoiEntities = entities;
        LastAoiBytes = bytes;
        Interlocked.Add(ref TotalAoiBytes, bytes);
    }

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
