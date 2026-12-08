using System.Net;
using System.Net.WebSockets;
using RedmoonM.Host;
using RedmoonM.Persistence;
using RedmoonM.Persistence.Entities;
using RedmoonM.Server;
using RedmoonM.Server.Seeding;
using RedmoonM.Server.Admin;
using RedmoonM.Server.Auth;
using RedmoonM.Server.Catalogs;
using RedmoonM.Server.World;
using RedmoonM.Server.Gm;

var builder = WebApplication.CreateBuilder(args);

var options = new ServerOptions();
builder.Configuration.GetSection("Game").Bind(options);
options.BindAddress = string.IsNullOrWhiteSpace(options.BindAddress) ? "0.0.0.0" : options.BindAddress;
options.Port = options.Port <= 0 ? 5555 : options.Port;

if (!Path.IsPathRooted(options.DatabasePath))
{
    options.DatabasePath = Path.Combine(builder.Environment.ContentRootPath, options.DatabasePath);
}

var databaseDirectory = Path.GetDirectoryName(options.DatabasePath);
if (!string.IsNullOrEmpty(databaseDirectory))
{
    Directory.CreateDirectory(databaseDirectory);
}

var dbOptions = GameDatabase.BuildOptions(options.DatabasePath);

// Load seed/ first: items, skills, classes, monsters, maps, experience curve and economy all
// come from the seed bundle. Without it the server falls back to the generated catalog.
var bootLogger = LoggerFactory.Create(b => b.AddSimpleConsole()).CreateLogger("RedmoonM.Host");
var seeded = SeedWorld.ApplyFromDirectory(SeedLoader.FindDirectory(options.SeedDirectory));
if (seeded is not null)
{
    bootLogger.LogInformation(
        "seed loaded from {Directory}: items={Items} skills={Skills} classes={Classes} monsters={Monsters} maps={Maps} curve={Curve}",
        seeded.Bundle.Directory, seeded.Items.Count, seeded.Skills.Count, seeded.Classes.Count,
        seeded.MonsterTemplates.Count, seeded.Maps.Count, seeded.Bundle.Curve.Count);
}
else
{
    bootLogger.LogWarning("seed/ 를 찾지 못해 코드 기본 카탈로그로 기동합니다 (개발 폴백)");
}

// The item catalog is generated from seed/items.json; the manager sees the same rows.
var catalog = ItemCatalog.ToItemRows().Concat(GameDatabase.DefaultItems()).ToList();

var schemaChanges = GameDatabase.Initialize(dbOptions, itemCatalog: catalog);

builder.Services.AddSingleton(options);
builder.Services.AddSingleton(dbOptions);
builder.Services.AddSingleton(new LoginTicketStore());
builder.Services.AddSingleton<AuthService>();
builder.Services.AddSingleton<GameServerAdmin>();
// Constructed explicitly: DI would otherwise inject an empty IEnumerable<MonsterTemplate>
// and the world would start without a single monster.
builder.Services.AddSingleton(sp => new GameCore(
    dbOptions,
    options,
    SharedRandom.Instance,
    sp.GetRequiredService<ILogger<GameCore>>(),
    SeedWorld.Templates,
    sp.GetRequiredService<LoginTicketStore>()));
builder.Services.AddSingleton<TcpGameServer>();
builder.Services.AddHostedService(sp => sp.GetRequiredService<TcpGameServer>());
builder.Services.AddHostedService<TcpLoginServer>();
builder.Services.AddHostedService<TickService>();

var app = builder.Build();
app.UseWebSockets();

var core = app.Services.GetRequiredService<GameCore>();
var logger = app.Services.GetRequiredService<ILogger<Program>>();
var auth = app.Services.GetRequiredService<AuthService>();
var admin = app.Services.GetRequiredService<GameServerAdmin>();

// A fresh login on the login server ends the session the account still holds here.
auth.OnDuplicateLogin = (accountId, reason) => core.KickAccount(accountId, reason);
// Draining/maintenance closes the login server too, not just the game listener.
auth.LoginAllowed = () => core.LoginAllowed;

// //reload items|skills reads the seed files; the path is configuration so a deployment can point elsewhere.
var seedDirectory = options.SeedDirectory;
if (!Path.IsPathRooted(seedDirectory))
{
    // Look for items.json in the content root and up to two parents (src/<Project> → repo root).
    var candidates = new[]
    {
        Path.Combine(builder.Environment.ContentRootPath, seedDirectory),
        Path.Combine(builder.Environment.ContentRootPath, "..", seedDirectory),
        Path.Combine(builder.Environment.ContentRootPath, "..", "..", seedDirectory),
        Path.Combine(AppContext.BaseDirectory, seedDirectory),
    };
    seedDirectory = candidates.FirstOrDefault(c => File.Exists(Path.Combine(c, "items.json")))
                    ?? candidates[0];
}

core.ConfigureSeedDirectory(seedDirectory);
logger.LogInformation("seed directory for //reload: {Directory}", seedDirectory);

if (schemaChanges.Count > 0)
{
    logger.LogInformation("schema upgrade applied: {Changes}", string.Join(", ", schemaChanges));
}

var purged = await core.PurgeExpiredCharactersAsync();
if (purged > 0)
{
    logger.LogInformation("purged {Count} characters past their deletion grace period", purged);
}

bool InternalAllowed(HttpContext context)
{
    if (!string.IsNullOrEmpty(options.InternalKey))
    {
        return context.Request.Headers["X-Internal-Key"].ToString() == options.InternalKey;
    }

    return context.Connection.RemoteIpAddress is { } ip && IPAddress.IsLoopback(ip);
}

app.MapGet("/", () => Results.Text(
    $"{options.ServerName} v{options.Version}\nHTTP: health /health, metrics /metrics, WebSocket /ws\nTCP: {options.BindAddress}:{options.Port}\n",
    "text/plain; charset=utf-8"));

app.MapGet("/health", () =>
{
    var status = core.GetStatus();
    return Results.Json(new
    {
        status = "ok",
        server = status.ServerName,
        version = status.Version,
        uptimeSeconds = status.UptimeSeconds,
        connections = status.Connections,
        onlinePlayers = status.OnlinePlayers,
        tps = status.Tps,
        tickMs = status.TickMs,
        tickCount = status.TickCount,
        mode = "tcp+websocket",
        tcpPort = status.Port,
        loginPort = status.LoginPort,
        loginTickets = core.Tickets.TicketCount,
        phase = core.Phase.ToString(),
        snapshotsSent = core.Metrics.TotalSnapshots,
        packetErrors = core.Metrics.TotalPacketErrors,
        reconnects = core.Metrics.TotalReconnects,
    });
});

app.MapGet("/metrics", () =>
{
    var status = core.GetStatus();
    var metrics = core.Metrics;
    var text = $"""
        # HELP redmoon_connections Currently open game connections.
        # TYPE redmoon_connections gauge
        redmoon_connections {status.Connections}
        # HELP redmoon_players_online Players inside the world.
        # TYPE redmoon_players_online gauge
        redmoon_players_online {status.OnlinePlayers}
        # HELP redmoon_tps Simulation ticks per second.
        # TYPE redmoon_tps gauge
        redmoon_tps {status.Tps.ToString("0.##", System.Globalization.CultureInfo.InvariantCulture)}
        # HELP redmoon_tick_latency_ms Duration of the last simulation tick in milliseconds.
        # TYPE redmoon_tick_latency_ms gauge
        redmoon_tick_latency_ms {status.TickMs.ToString("0.###", System.Globalization.CultureInfo.InvariantCulture)}
        # HELP redmoon_tick_total Simulation ticks since start.
        # TYPE redmoon_tick_total counter
        redmoon_tick_total {status.TickCount}
        # HELP redmoon_frames_in_total Decoded client frames.
        # TYPE redmoon_frames_in_total counter
        redmoon_frames_in_total {metrics.TotalFramesIn}
        # HELP redmoon_frames_out_total Sent server frames.
        # TYPE redmoon_frames_out_total counter
        redmoon_frames_out_total {metrics.TotalFramesOut}
        # HELP redmoon_errors_total Protocol and handler errors.
        # TYPE redmoon_errors_total counter
        redmoon_errors_total {status.TotalErrors}
        # HELP redmoon_uptime_seconds Seconds since the game host started.
        # TYPE redmoon_uptime_seconds gauge
        redmoon_uptime_seconds {status.UptimeSeconds}
        """;
    return Results.Text(text, "text/plain; version=0.0.4; charset=utf-8");
});

app.Map("/ws", async context =>
{
    if (!context.WebSockets.IsWebSocketRequest)
    {
        context.Response.StatusCode = StatusCodes.Status400BadRequest;
        await context.Response.WriteAsync("WebSocket handshake required");
        return;
    }

    using var socket = await context.WebSockets.AcceptWebSocketAsync();
    var remote = context.Connection.RemoteIpAddress?.ToString() ?? "ws";
    var transport = new WebSocketTransport(socket, $"{remote}:ws");
    var linkLogger = context.RequestServices.GetRequiredService<ILoggerFactory>().CreateLogger("WebSocketLink");
    var link = new ClientLink(core, transport, linkLogger);
    core.Metrics.ConnectionOpened();
    logger.LogInformation("websocket connected {Remote} (connections={Connections})", remote, core.Metrics.CurrentConnections);

    var buffer = new byte[8192];
    try
    {
        while (socket.State == WebSocketState.Open && !context.RequestAborted.IsCancellationRequested)
        {
            var result = await socket.ReceiveAsync(buffer, context.RequestAborted);
            if (result.MessageType == WebSocketMessageType.Close)
            {
                break;
            }

            await link.OnDataAsync(buffer.AsMemory(0, result.Count), context.RequestAborted);
        }
    }
    catch (OperationCanceledException)
    {
        // client went away
    }
    catch (WebSocketException ex)
    {
        logger.LogDebug(ex, "websocket ended {Remote}", remote);
    }
    finally
    {
        if (link.Session is not null)
        {
            core.OnTransportClosed(link.Session, transport);
        }

        core.Metrics.ConnectionClosed();
        logger.LogInformation("websocket disconnected {Remote} (connections={Connections})", remote, core.Metrics.CurrentConnections);
    }
});

app.MapGet("/internal/state", (HttpContext context) =>
    InternalAllowed(context)
        ? Results.Json(new
        {
            status = core.GetStatus(),
            phase = core.Phase.ToString(),
            snapshotsSent = core.Metrics.TotalSnapshots,
            packetErrors = core.Metrics.TotalPacketErrors,
            reconnects = core.Metrics.TotalReconnects,
            online = admin.Players(),
        })
        : Results.Unauthorized());

app.MapInternalApi(core, admin, options, MonsterTemplate.Default);

app.MapPost("/internal/kick", async (HttpContext context) =>
{
    if (!InternalAllowed(context))
    {
        return Results.Unauthorized();
    }

    var body = await context.Request.ReadFromJsonAsync<KickRequest>();
    if (body is null || body.AccountId <= 0)
    {
        return Results.BadRequest(new { ok = false, message = "accountId required" });
    }

    var kicked = core.KickAccount(body.AccountId, body.Reason ?? "운영자에 의해 접속이 종료되었습니다");
    return Results.Json(new { ok = kicked, accountId = body.AccountId, kicked });
});

app.MapPost("/internal/announce", async (HttpContext context) =>
{
    if (!InternalAllowed(context))
    {
        return Results.Unauthorized();
    }

    var body = await context.Request.ReadFromJsonAsync<AnnounceRequest>();
    if (body is null || string.IsNullOrWhiteSpace(body.Text))
    {
        return Results.BadRequest(new { ok = false, message = "text required" });
    }

    core.BroadcastSystemMessage(body.Text.Trim());
    return Results.Json(new { ok = true, online = core.OnlinePlayers });
});

app.Run();

internal sealed record KickRequest(long AccountId, string? Reason);

internal sealed record AnnounceRequest(string Text);
