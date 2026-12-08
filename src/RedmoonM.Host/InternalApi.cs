using RedmoonM.Protocol.Messages;
using RedmoonM.Server;
using RedmoonM.Server.Admin;
using RedmoonM.Server.Gm;
using RedmoonM.Server.World;

namespace RedmoonM.Host;

/// <summary>
/// The host's internal control API surface used by the manager console (shared key or loopback).
/// Registered from Program.cs so the endpoint table stays readable.
/// </summary>
public static class InternalApi
{
    public static void MapInternalApi(this WebApplication app, GameCore core, GameServerAdmin admin,
        ServerOptions options, IReadOnlyList<MonsterTemplate> templates)
    {
        var logger = app.Services.GetRequiredService<ILoggerFactory>().CreateLogger("InternalApi");

        app.MapGet("/internal/players", (HttpContext context) =>
            InternalAllowed(context, options) ? Results.Json(admin.Players()) : Results.Unauthorized());

        app.MapGet("/internal/spawns", (HttpContext context) =>
            InternalAllowed(context, options)
                ? Results.Json(new
                {
                    templates = admin.Spawns(templates),
                    phase = core.Phase.ToString(),
                    worldEntities = core.World.Entities.Count,
                })
                : Results.Unauthorized());

        app.MapPost("/internal/teleport", async (HttpContext context) =>
        {
            if (!InternalAllowed(context, options))
            {
                return Results.Unauthorized();
            }

            var body = await context.Request.ReadFromJsonAsync<TeleportBody>();
            if (body is null || string.IsNullOrWhiteSpace(body.Character))
            {
                return Results.BadRequest(new { ok = false, message = "character required" });
            }

            var actor = body.Actor ?? "manager";
            var (ok, message) = await admin.TeleportAsync(body.Character, body.X, body.Y, actor, Ip(context));
            return Results.Json(new { ok, message });
        });

        app.MapPost("/internal/summon", async (HttpContext context) =>
        {
            if (!InternalAllowed(context, options))
            {
                return Results.Unauthorized();
            }

            var body = await context.Request.ReadFromJsonAsync<CharacterBody>();
            if (body is null || string.IsNullOrWhiteSpace(body.Character))
            {
                return Results.BadRequest(new { ok = false, message = "character required" });
            }

            var (ok, message) = await admin.SummonToTownAsync(body.Character, body.Actor ?? "manager", Ip(context));
            return Results.Json(new { ok, message });
        });

        app.MapPost("/internal/whisper", async (HttpContext context) =>
        {
            if (!InternalAllowed(context, options))
            {
                return Results.Unauthorized();
            }

            var body = await context.Request.ReadFromJsonAsync<WhisperBody>();
            if (body is null || string.IsNullOrWhiteSpace(body.Character) || string.IsNullOrWhiteSpace(body.Text))
            {
                return Results.BadRequest(new { ok = false, message = "character and text required" });
            }

            var (ok, message) = await admin.WhisperAsync(body.Character, body.Text, body.Actor ?? "운영자", Ip(context));
            return Results.Json(new { ok, message });
        });

        app.MapPost("/internal/kick-character", async (HttpContext context) =>
        {
            if (!InternalAllowed(context, options))
            {
                return Results.Unauthorized();
            }

            var body = await context.Request.ReadFromJsonAsync<CharacterBody>();
            if (body is null || string.IsNullOrWhiteSpace(body.Character))
            {
                return Results.BadRequest(new { ok = false, message = "character required" });
            }

            var (ok, message) = await admin.KickAsync(body.Character, body.Reason ?? "운영자 요청", body.Actor ?? "manager", Ip(context));
            return Results.Json(new { ok, message });
        });

        app.MapPost("/internal/spawn", async (HttpContext context) =>
        {
            if (!InternalAllowed(context, options))
            {
                return Results.Unauthorized();
            }

            var body = await context.Request.ReadFromJsonAsync<SpawnBody>();
            if (body is null)
            {
                return Results.BadRequest(new { ok = false, message = "templateId required" });
            }

            var (ok, message) = await admin.SpawnAsync(body.TemplateId, body.Count, body.Actor ?? "manager", Ip(context), templates);
            return Results.Json(new { ok, message });
        });

        app.MapPost("/internal/reload", async (HttpContext context) =>
        {
            if (!InternalAllowed(context, options))
            {
                return Results.Unauthorized();
            }

            var body = await context.Request.ReadFromJsonAsync<ReloadBody>();
            var (ok, message) = await admin.ReloadAsync(body?.What ?? "seed", body?.Actor ?? "manager", Ip(context));
            return Results.Json(new { ok, message, what = body?.What ?? "seed" });
        });

        app.MapGet("/internal/phase", (HttpContext context) =>
            InternalAllowed(context, options)
                ? Results.Json(new { phase = core.Phase.ToString(), loginAllowed = core.LoginAllowed, loginTickets = core.Tickets.TicketCount })
                : Results.Unauthorized());

        app.MapPost("/internal/phase", async (HttpContext context) =>
        {
            if (!InternalAllowed(context, options))
            {
                return Results.Unauthorized();
            }

            var body = await context.Request.ReadFromJsonAsync<PhaseBody>();
            if (body is null || !Enum.TryParse<ServerPhase>(body.Phase, true, out var phase))
            {
                return Results.BadRequest(new { ok = false, message = "phase must be Online|Draining|Maintenance" });
            }

            var (ok, message) = await admin.SetPhaseAsync(phase, body.Actor ?? "manager", Ip(context));
            if (phase == ServerPhase.Maintenance)
            {
                foreach (var session in core.Sessions.Where(s => s.InWorld).ToList())
                {
                    core.Disconnect(session, "서버 점검으로 접속이 종료됩니다");
                }
            }

            logger.LogInformation("phase changed to {Phase} by {Actor}", phase, body.Actor);
            return Results.Json(new { ok, message, phase = phase.ToString() });
        });

        app.MapPost("/internal/gm", async (HttpContext context) =>
        {
            if (!InternalAllowed(context, options))
            {
                return Results.Unauthorized();
            }

            var body = await context.Request.ReadFromJsonAsync<GmBody>();
            if (body is null || string.IsNullOrWhiteSpace(body.Command))
            {
                return Results.BadRequest(new { ok = false, message = "command required" });
            }

            // The manager sends the command as a GM-level operator; the game core enforces the level.
            var session = string.IsNullOrWhiteSpace(body.Character) ? null : core.FindSessionByName(body.Character);
            if (session is null)
            {
                return Results.BadRequest(new { ok = false, message = "대상 캐릭터가 접속 중이 아닙니다" });
            }

            var outcome = await core.ExecuteGmCommandAsync(session, new GmCommandRequest(body.Command));
            return Results.Json(new { ok = outcome.Ok, message = outcome.Message, command = outcome.Command });
        });
    }

    private static bool InternalAllowed(HttpContext context, ServerOptions options)
    {
        if (!string.IsNullOrEmpty(options.InternalKey))
        {
            return context.Request.Headers["X-Internal-Key"].ToString() == options.InternalKey;
        }

        return context.Connection.RemoteIpAddress is { } ip && System.Net.IPAddress.IsLoopback(ip);
    }

    private static string Ip(HttpContext context) => context.Connection.RemoteIpAddress?.ToString() ?? string.Empty;

    public sealed record TeleportBody(string Character, int X, int Y, string? Actor);
    public sealed record CharacterBody(string Character, string? Actor, string? Reason);
    public sealed record WhisperBody(string Character, string Text, string? Actor);
    public sealed record SpawnBody(int TemplateId, int Count, string? Actor);
    public sealed record ReloadBody(string? What, string? Actor);
    public sealed record PhaseBody(string Phase, string? Actor);
    public sealed record GmBody(string Command, string? Character);
}
