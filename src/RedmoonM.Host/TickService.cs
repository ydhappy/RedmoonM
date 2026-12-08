using RedmoonM.Server;

namespace RedmoonM.Host;

/// <summary>Drives the fixed-rate simulation loop (20 Hz by default).</summary>
public sealed class TickService : BackgroundService
{
    private readonly GameCore _core;
    private readonly ServerOptions _options;
    private readonly ILogger<TickService> _logger;

    public TickService(GameCore core, ServerOptions options, ILogger<TickService> logger)
    {
        _core = core;
        _options = options;
        _logger = logger;
    }

    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        var tickRate = Math.Clamp(_options.TickRate, 1, 100);
        var interval = TimeSpan.FromMilliseconds(1000.0 / tickRate);
        _logger.LogInformation("simulation loop started at {TickRate} Hz", tickRate);

        using var timer = new PeriodicTimer(interval);
        try
        {
            while (await timer.WaitForNextTickAsync(stoppingToken))
            {
                _core.Tick(ServerMetrics.NowMs());
            }
        }
        catch (OperationCanceledException)
        {
            // normal shutdown
        }
        finally
        {
            await _core.PersistAllAsync();
            _logger.LogInformation("simulation loop stopped after {Ticks} ticks", _core.Metrics.TickCount);
        }
    }
}
