using Microsoft.EntityFrameworkCore;
using RedmoonM.Persistence;
using RedmoonM.Persistence.Entities;
using RedmoonM.Server;
using RedmoonM.Server.Catalogs;
using RedmoonM.Server.Gm;
using RedmoonM.Server.World;

namespace RedmoonM.Manager;

/// <summary>
/// The operational screens added for 0.2.0: online players, character detail, item catalog,
/// monster/spawn management, the maintenance state machine, extra metrics and operator roles.
/// Every endpoint re-checks the caller's role on the server side; the browser only hides buttons.
/// </summary>
public static class ManagerEndpoints
{
    public static void MapAdminTools(
        this WebApplication app,
        DbContextOptions<GameDbContext> dbOptions,
        AdminTokenStore tokens,
        HostControlClient host,
        ManagerOperations ops,
        ServerOptions? serverOptions = null)
    {
        var levelResolver = new Func<AdminPrincipal, byte>(p => AccessLevels.FromRole(p.Role));

        // ------------------------------------------------------------ online players

        app.MapGet("/api/online", async (HttpContext ctx) =>
        {
            if (!Authorized(ctx, tokens, out var principal, out var fail, AccessLevels.GM))
            {
                return fail!;
            }

            var players = await host.GetOnlineAsync();
            return Results.Json(new
            {
                online = players,
                phase = await host.GetPhaseAsync(),
                viewerLevel = levelResolver(principal!),
                canSummon = levelResolver(principal!) >= AccessLevels.GM,
                canKick = levelResolver(principal!) >= AccessLevels.GM,
                canTeleport = levelResolver(principal!) >= AccessLevels.GM,
            });
        });

        app.MapPost("/api/online/action", async (HttpContext ctx) =>
        {
            if (!Authorized(ctx, tokens, out var principal, out var fail, AccessLevels.GM))
            {
                return fail!;
            }

            var body = await ctx.Request.ReadFromJsonAsync<OnlineActionBody>();
            if (body is null || string.IsNullOrWhiteSpace(body.Character))
            {
                return Results.BadRequest(new { error = "character가 필요합니다" });
            }

            (bool Ok, string Message) result = body.Action switch
            {
                "summon" => await host.SummonAsync(body.Character, principal!.Name),
                "teleport" => await host.TeleportAsync(body.Character, body.X, body.Y, principal!.Name),
                "whisper" => await host.WhisperAsync(body.Character, body.Text ?? string.Empty, principal!.Name),
                "kick" => await host.KickCharacterAsync(body.Character, principal!.Name, body.Reason ?? "운영자 요청"),
                _ => (false, "알 수 없는 동작입니다"),
            };

            await WriteAuditAsync(dbOptions, principal!, $"online_{body.Action}", "character", "0", body.Character,
                body.Reason ?? body.Action, result.Message, Ip(ctx), result.Ok ? "ok" : "failed");
            return Results.Json(new { ok = result.Ok, message = result.Message });
        });

        // ------------------------------------------------------------ character detail

        app.MapGet("/api/characters/{id:long}", async (long id, HttpContext ctx) =>
        {
            if (!Authorized(ctx, tokens, out var principal, out var fail, AccessLevels.GM))
            {
                return fail!;
            }

            await using var db = new GameDbContext(dbOptions);
            var character = await db.Characters.FirstOrDefaultAsync(c => c.Id == id);
            if (character is null)
            {
                return Results.NotFound(new { error = "캐릭터를 찾을 수 없습니다" });
            }

            var inventory = await db.Inventory
                .Where(i => i.CharacterId == id)
                .Join(db.Items, i => i.ItemId, item => item.Id, (i, item) => new
                {
                    entryId = i.Id,
                    code = item.Code,
                    name = item.Name,
                    quantity = i.Quantity,
                    enhance = i.EnhanceLevel,
                    slot = i.EquipSlot,
                    attack = item.Attack,
                    defense = item.Defense,
                })
                .ToListAsync();

            var skills = await db.CharacterSkills.Where(s => s.CharacterId == id)
                .Select(s => new { s.SkillId, s.SkillLevel, s.LearnedAtUtc }).ToListAsync();
            var quests = await db.QuestProgress.Where(q => q.CharacterId == id)
                .Select(q => new { q.QuestId, q.Progress, q.State }).ToListAsync();
            var membership = await db.GuildMembers.FirstOrDefaultAsync(m => m.CharacterId == id);
            var unclaimedMail = await db.Mail.CountAsync(m => m.CharacterId == id && !m.IsClaimed);
            var audits = await db.AuditLogs
                .Where(a => a.TargetName == character.Name || a.TargetId == id.ToString())
                .OrderByDescending(a => a.Id).Take(10)
                .Select(a => new { a.Id, a.OperatorName, a.Action, a.Result, a.Reason, a.CreatedAtUtc, a.IpAddress })
                .ToListAsync();

            var online = await host.GetOnlineAsync();
            var isOnline = online is { ValueKind: System.Text.Json.JsonValueKind.Array } &&
                           online.Value.EnumerateArray().Any(e => e.TryGetProperty("characterId", out var cid) && cid.GetInt64() == id);

            return Results.Json(new
            {
                character = new
                {
                    character.Id,
                    character.Name,
                    character.Class,
                    className = ClassCatalog.ById(character.Class).Name,
                    character.Level,
                    character.Exp,
                    character.Gold,
                    character.Honor,
                    character.Str,
                    character.Spr,
                    character.Dex,
                    character.Pow,
                    character.StatPoints,
                    character.Hp,
                    character.MaxHp,
                    character.Mp,
                    character.MaxMp,
                    character.X,
                    character.Y,
                    character.Channel,
                    character.Guild,
                    character.PvpKills,
                    character.PvpDeaths,
                    character.DeletedAtUtc,
                    online = isOnline,
                },
                inventory,
                skills = skills.Select(s => new
                {
                    s.SkillId,
                    name = SkillCatalog.Find(s.SkillId)?.Name ?? s.SkillId,
                    level = s.SkillLevel,
                    learnedAtUtc = s.LearnedAtUtc,
                }),
                quests = quests.Select(q => new
                {
                    q.QuestId,
                    title = QuestCatalog.Find(q.QuestId)?.Title ?? $"#{q.QuestId}",
                    q.Progress,
                    q.State,
                }),
                guildRank = membership?.Rank ?? 0,
                unclaimedMail,
                audits,
                viewerLevel = levelResolver(principal!),
            });
        });

        // ------------------------------------------------------------ item catalog

        app.MapGet("/api/catalog/items", (HttpContext ctx) =>
        {
            if (!Authorized(ctx, tokens, out _, out var fail, AccessLevels.GM))
            {
                return fail!;
            }

            var q = ctx.Request.Query["q"].ToString().Trim();
            var grade = ctx.Request.Query["grade"].ToString().Trim();
            var slot = ctx.Request.Query["slot"].ToString().Trim();

            var rows = ItemCatalog.All
                .Where(i => q.Length == 0 || i.Code.Contains(q, StringComparison.OrdinalIgnoreCase) || i.Name.Contains(q))
                .Where(i => grade.Length == 0 || i.Grade == grade)
                .Where(i => slot.Length == 0 || i.Slot == slot)
                .OrderBy(i => i.Grade)
                .ThenBy(i => i.RequiredLevel)
                .Select(i => new
                {
                    i.Code,
                    i.Name,
                    i.Grade,
                    i.Slot,
                    i.Kind,
                    i.RequiredLevel,
                    i.Attack,
                    i.Defense,
                    i.Price,
                    sellPrice = i.SellPrice,
                })
                .Take(200)
                .ToList();

            return Results.Json(new
            {
                count = ItemCatalog.All.Count,
                grades = ItemCatalog.All.Select(i => i.Grade).Distinct().OrderBy(g => g).ToList(),
                slots = ItemCatalog.All.Select(i => i.Slot).Distinct().OrderBy(s => s).ToList(),
                items = rows,
            });
        });

        app.MapGet("/api/catalog/items/{code}", (string code, HttpContext ctx) =>
        {
            if (!Authorized(ctx, tokens, out _, out var fail, AccessLevels.GM))
            {
                return fail!;
            }

            var item = ItemCatalog.Find(code);
            if (item is null)
            {
                return Results.NotFound(new { error = "아이템을 찾을 수 없습니다" });
            }

            var dropSources = MonsterTemplate.Default
                .Where(t => string.Equals(t.DropItemCode, item.Code, StringComparison.OrdinalIgnoreCase))
                .Select(t => new { templateId = t.TemplateId, name = t.Name, level = t.Level, chance = t.DropChance });
            var refine = ItemCatalog.RefineOutput(item);

            return Results.Json(new
            {
                item = new
                {
                    item.Code,
                    item.Name,
                    item.Grade,
                    item.Slot,
                    item.Category,
                    item.RequiredLevel,
                    item.Attack,
                    item.Defense,
                    item.Price,
                    sellPrice = item.SellPrice,
                    item.Classes,
                },
                dropSources,
                refine = new { code = refine.Code, quantity = refine.Quantity },
                enhanceTable = EnhancementTable.Steps.Select(s => new
                {
                    s.Level,
                    s.SuccessRate,
                    s.BreakRate,
                    s.FailEffect,
                    cost = ItemCatalog.EnhanceCost(item, s.Level - 1),
                }),
            });
        });

        // ------------------------------------------------------------ monsters / spawns

        app.MapGet("/api/monsters", async (HttpContext ctx) =>
        {
            if (!Authorized(ctx, tokens, out var principal, out var fail, AccessLevels.GM))
            {
                return fail!;
            }

            var spawns = await host.GetSpawnsAsync();
            return Results.Json(new
            {
                host = spawns,
                templates = MonsterTemplate.Default,
                canSpawn = levelResolver(principal!) >= AccessLevels.GM,
                canReload = levelResolver(principal!) >= AccessLevels.Admin,
            });
        });

        app.MapPost("/api/monsters/spawn", async (HttpContext ctx) =>
        {
            if (!Authorized(ctx, tokens, out var principal, out var fail, AccessLevels.GM))
            {
                return fail!;
            }

            var body = await ctx.Request.ReadFromJsonAsync<SpawnBody>();
            if (body is null)
            {
                return Results.BadRequest(new { error = "templateId가 필요합니다" });
            }

            var result = await host.SpawnAsync(body.TemplateId, body.Count, principal!.Name);
            await WriteAuditAsync(dbOptions, principal, "spawn", "monster", body.TemplateId.ToString(), string.Empty,
                "운영자 소환", result.Message, Ip(ctx), result.Ok ? "ok" : "failed");
            return Results.Json(new { ok = result.Ok, message = result.Message });
        });

        app.MapPost("/api/reload", async (HttpContext ctx) =>
        {
            if (!Authorized(ctx, tokens, out var principal, out var fail, AccessLevels.Admin))
            {
                return fail!;
            }

            var body = await ctx.Request.ReadFromJsonAsync<ReloadBody>();
            var what = body?.What ?? "seed";
            var result = await host.ReloadAsync(what, principal!.Name);
            await WriteAuditAsync(dbOptions, principal, "reload", "server", "0", what, "카탈로그 재적재",
                result.Message, Ip(ctx), result.Ok ? "ok" : "failed");
            return Results.Json(new { ok = result.Ok, message = result.Message, what });
        });

        // ------------------------------------------------------------ maintenance phase

        app.MapGet("/api/phase", async (HttpContext ctx) =>
        {
            if (!Authorized(ctx, tokens, out var principal, out var fail, AccessLevels.GM))
            {
                return fail!;
            }

            var phase = await host.GetPhaseAsync();
            return Results.Json(new
            {
                host = phase,
                viewerLevel = levelResolver(principal!),
                canChange = levelResolver(principal!) >= AccessLevels.Admin,
            });
        });

        app.MapPost("/api/phase", async (HttpContext ctx) =>
        {
            if (!Authorized(ctx, tokens, out var principal, out var fail, AccessLevels.Admin))
            {
                return fail!;
            }

            var body = await ctx.Request.ReadFromJsonAsync<PhaseBody>();
            var phase = (body?.Phase ?? string.Empty).Trim();
            if (phase is not ("Online" or "Draining" or "Maintenance"))
            {
                return Results.BadRequest(new { error = "phase는 Online|Draining|Maintenance 중 하나입니다" });
            }

            var result = await host.SetPhaseAsync(phase, principal!.Name);
            await WriteAuditAsync(dbOptions, principal, "phase_change", "server", "0", "전체", "점검 상태 전환",
                $"{phase} · {result.Message}", Ip(ctx), result.Ok ? "ok" : "failed");
            return Results.Json(new { ok = result.Ok, message = result.Message, phase });
        });

        // ------------------------------------------------------------ extra metrics

        app.MapGet("/api/metrics", async (HttpContext ctx) =>
        {
            if (!Authorized(ctx, tokens, out _, out var fail, AccessLevels.GM))
            {
                return fail!;
            }

            var state = await host.GetStateAsync();
            return Results.Json(state);
        });

        // ------------------------------------------------------------ operators

        app.MapGet("/api/operators", async (HttpContext ctx) =>
        {
            if (!Authorized(ctx, tokens, out var principal, out var fail, AccessLevels.Admin))
            {
                return fail!;
            }

            await using var db = new GameDbContext(dbOptions);
            var operators = await db.Operators
                .OrderBy(o => o.Id)
                .Select(o => new { o.Id, o.Name, o.Role, o.LastLoginAtUtc, o.LastLoginIp, o.CreatedAtUtc })
                .ToListAsync();

            return Results.Json(new
            {
                operators,
                viewerLevel = levelResolver(principal!),
                roles = new[] { "GM", "ADMIN", "SYS" },
            });
        });

        app.MapPost("/api/operators/{name}/role", async (string name, HttpContext ctx) =>
        {
            if (!Authorized(ctx, tokens, out var principal, out var fail, AccessLevels.Admin))
            {
                return fail!;
            }

            var body = await ctx.Request.ReadFromJsonAsync<RoleBody>();
            var role = AccessLevels.Parse(body?.Role);
            if (role == AccessLevels.User)
            {
                return Results.BadRequest(new { error = "역할은 GM|ADMIN|SYS 중 하나입니다" });
            }

            var actorLevel = levelResolver(principal!);
            if (role > actorLevel)
            {
                return Results.Json(new { error = "자신보다 높은 등급은 부여할 수 없습니다" }, statusCode: 403);
            }

            if (string.Equals(name, principal!.Name, StringComparison.Ordinal))
            {
                return Results.BadRequest(new { error = "자기 자신의 역할은 바꿀 수 없습니다" });
            }

            await using var db = new GameDbContext(dbOptions);
            var target = await db.Operators.FirstOrDefaultAsync(o => o.Name == name);
            if (target is null)
            {
                return Results.NotFound(new { error = "운영자를 찾을 수 없습니다" });
            }

            var before = target.Role;
            target.Role = AccessLevels.Name(role);
            ManagerOperations.AddAudit(db, principal, "operator_role", "operator", target.Id.ToString(), target.Name,
                body?.Reason ?? "역할 변경", $"{before} → {target.Role}");
            await db.SaveChangesAsync();
            return Results.Json(new { ok = true, name = target.Name, role = target.Role });
        });

        // ------------------------------------------------------------ audit chain

        app.MapGet("/api/audit/verify", async (HttpContext ctx) =>
        {
            if (!Authorized(ctx, tokens, out _, out var fail, AccessLevels.GM))
            {
                return fail!;
            }

            await using var db = new GameDbContext(dbOptions);
            var rows = db.AuditLogs.OrderBy(a => a.Id).ToList();
            var verification = AuditChain.Verify(rows);
            return Results.Json(new
            {
                ok = verification.Ok,
                checkedRows = verification.CheckedRows,
                legacyRows = verification.LegacyRows,
                brokenId = verification.BrokenId,
                headHash = verification.HeadHash,
            });
        });
    }

    // ---------------------------------------------------------------- helpers

    private static bool Authorized(HttpContext ctx, AdminTokenStore tokens, out AdminPrincipal? principal, out IResult? failure, byte minLevel)
    {
        var header = ctx.Request.Headers.Authorization.ToString();
        var token = header.StartsWith("Bearer ", StringComparison.OrdinalIgnoreCase)
            ? header[7..].Trim()
            : ctx.Request.Query["token"].ToString();
        principal = tokens.Resolve(token);
        failure = null;

        if (principal is null)
        {
            failure = Results.Json(new { error = "로그인이 필요합니다" }, statusCode: 401);
            return false;
        }

        if (AccessLevels.FromRole(principal.Role) < minLevel)
        {
            failure = Results.Json(new
            {
                error = $"{AccessLevels.Name(minLevel)} 이상 필요합니다",
                role = principal.Role,
            }, statusCode: 403);
            return false;
        }

        return true;
    }

    private static string Ip(HttpContext ctx) => ctx.Connection.RemoteIpAddress?.ToString() ?? string.Empty;

    private static async Task WriteAuditAsync(DbContextOptions<GameDbContext> dbOptions, AdminPrincipal principal,
        string action, string targetType, string targetId, string targetName, string reason, string detail,
        string ip, string result)
    {
        await using var db = new GameDbContext(dbOptions);
        AuditChain.Append(db, principal.Name, AccessLevels.Name(AccessLevels.FromRole(principal.Role)), action,
            targetType, targetId, targetName, reason, detail, ip, result);
        await db.SaveChangesAsync();
    }

    private sealed record OnlineActionBody(string Action, string Character, int X, int Y, string? Text, string? Reason);
    private sealed record SpawnBody(int TemplateId, int Count);
    private sealed record ReloadBody(string? What);
    private sealed record PhaseBody(string? Phase);
    private sealed record RoleBody(string? Role, string? Reason);
}
