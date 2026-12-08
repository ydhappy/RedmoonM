namespace RedmoonM.Server;

/// <summary>Deterministic random source so combat tests are repeatable.</summary>
public interface IRandom
{
    int Next(int minInclusive, int maxExclusive);
    double NextDouble();
}

public sealed class SharedRandom : IRandom
{
    public static readonly SharedRandom Instance = new();

    private readonly Random _random = new(unchecked(Environment.TickCount * 31));

    public int Next(int minInclusive, int maxExclusive) => _random.Next(minInclusive, maxExclusive);

    public double NextDouble() => _random.NextDouble();
}

/// <summary>Fixed-sequence random source for tests: values are returned in order, then repeated.</summary>
public sealed class ScriptedRandom : IRandom
{
    private readonly int[] _ints;
    private readonly double[] _doubles;
    private int _intIndex;
    private int _doubleIndex;

    public ScriptedRandom(int[]? ints = null, double[]? doubles = null)
    {
        _ints = ints is { Length: > 0 } ? ints : new[] { 0 };
        _doubles = doubles is { Length: > 0 } ? doubles : new[] { 0.5 };
    }

    public int Next(int minInclusive, int maxExclusive)
    {
        if (maxExclusive <= minInclusive)
        {
            return minInclusive;
        }

        var raw = _ints[_intIndex % _ints.Length];
        _intIndex++;
        var span = maxExclusive - minInclusive;
        var value = minInclusive + Math.Abs(raw % span);
        return value;
    }

    public double NextDouble()
    {
        var value = _doubles[_doubleIndex % _doubles.Length];
        _doubleIndex++;
        return value;
    }
}
