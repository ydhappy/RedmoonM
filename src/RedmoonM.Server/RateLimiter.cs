namespace RedmoonM.Server;

/// <summary>Per-session token bucket limiter. Pure logic, unit tested without a socket.</summary>
public sealed class RateLimiter
{
    private readonly Dictionary<string, Bucket> _buckets = new(StringComparer.Ordinal);

    public bool TryAcquire(string bucketName, int capacity, double refillPerSecond, long nowMs)
    {
        if (capacity <= 0)
        {
            return false;
        }

        if (!_buckets.TryGetValue(bucketName, out var bucket))
        {
            bucket = new Bucket { Tokens = capacity, LastRefillMs = nowMs };
            _buckets[bucketName] = bucket;
        }

        var elapsed = nowMs - bucket.LastRefillMs;
        if (elapsed > 0)
        {
            bucket.Tokens = Math.Min(capacity, bucket.Tokens + (elapsed / 1000.0) * refillPerSecond);
            bucket.LastRefillMs = nowMs;
        }

        if (bucket.Tokens < 1.0)
        {
            return false;
        }

        bucket.Tokens -= 1.0;
        return true;
    }

    public double Remaining(string bucketName, int capacity) =>
        _buckets.TryGetValue(bucketName, out var bucket) ? bucket.Tokens : capacity;

    private sealed class Bucket
    {
        public double Tokens;
        public long LastRefillMs;
    }
}
