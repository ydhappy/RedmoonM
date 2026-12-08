using Microsoft.EntityFrameworkCore;
using RedmoonM.Manager;
using RedmoonM.Persistence;
using RedmoonM.Persistence.Entities;

var builder = WebApplication.CreateBuilder(args);

var dbPath = builder.Configuration["Game:DatabasePath"] ?? "data/redmoon.db";
if (!Path.IsPathRooted(dbPath))
{
    dbPath = Path.Combine(builder.Environment.ContentRootPath, dbPath);
}

var dbDirectory = Path.GetDirectoryName(dbPath);
if (!string.IsNullOrEmpty(dbDirectory))
{
    Directory.CreateDirectory(dbDirectory);
}

var backupDirectory = builder.Configuration["Manager:BackupDirectory"] ?? "backups";
if (!Path.IsPathRooted(backupDirectory))
{
    backupDirectory = Path.Combine(builder.Environment.ContentRootPath, backupDirectory);
}

Directory.CreateDirectory(backupDirectory);

var operatorSeeds = builder.Configuration.GetSection("Manager:Operators").Get<List<OperatorSeedConfig>>()
    ?? new List<OperatorSeedConfig>
    {
        new() { Name = "admin", Password = "redmoon-admin", Role = "admin" },
        new() { Name = "gm01", Password = "redmoon-gm", Role = "GM" },
    };

var dbOptions = GameDatabase.BuildOptions(dbPath);
GameDatabase.Initialize(dbOptions, operatorSeeds.Select(s => new OperatorSeed(s.Name, s.Password, s.Role)));

builder.Services.AddSingleton(dbOptions);
builder.Services.AddSingleton(new AdminTokenStore());
builder.Services.AddSingleton(new ManagerPaths(dbPath, backupDirectory));
builder.Services.AddSingleton<ManagerOperations>();
builder.Services.AddHttpClient<HostControlClient>();

var app = builder.Build();
app.UseDefaultFiles();
app.UseStaticFiles();

var tokens = app.Services.GetRequiredService<AdminTokenStore>();
var host = app.Services.GetRequiredService<HostControlClient>();
var paths = app.Services.GetRequiredService<ManagerPaths>();
var ops = app.Services.GetRequiredService<ManagerOperations>();

app.MapAdminTools(dbOptions, tokens, host, ops);
var logger = app.Services.GetRequiredService<ILogger<Program>>();
var version = typeof(Program).Assembly.GetName().Version?.ToString(3) ?? "0.1.0";
var startedAt = DateTimeOffset.UtcNow;

app.MapGet("/health", () => Results.Json(new { status = "ok", service = "manager", version }));

// ---------------------------------------------------------------- auth

app.MapPost("/api/login", async (HttpContext ctx) =>
{
    var body = await ctx.Request.ReadFromJsonAsync<LoginBody>();
    if (body is null || string.IsNullOrWhiteSpace(body.Name) || string.IsNullOrEmpty(body.Password))
    {
        return Results.BadRequest(new { error = "이름과 비밀번호를 입력하세요" });
    }

    await using var db = new GameDbContext(dbOptions);
    var op = await db.Operators.FirstOrDefaultAsync(o => o.Name == body.Name.Trim());
    if (op is null || !PasswordHasher.Verify(body.Password, op.PasswordHash))
    {
        logger.LogWarning("operator login failed name={Name} remote={Remote}", body.Name, ctx.Connection.RemoteIpAddress);
        return Results.Json(new { error = "운영자 이름 또는 비밀번호가 올바르지 않습니다" }, statusCode: 401);
    }

    op.LastLoginAtUtc = DateTime.UtcNow;
    op.LastLoginIp = ctx.Connection.RemoteIpAddress?.ToString() ?? string.Empty;
    await db.SaveChangesAsync();

    var principal = tokens.Issue(op.Name, op.Role);
    logger.LogInformation("operator login name={Name} role={Role}", op.Name, op.Role);
    return Results.Json(new { token = principal.Token, name = principal.Name, role = principal.Role, expiresAt = principal.ExpiresAt });
});

app.MapPost("/api/logout", (HttpContext ctx) =>
{
    var principal = Authenticate(ctx);
    if (principal is null)
    {
        return Results.Unauthorized();
    }

    tokens.Revoke(principal.Token);
    return Results.Json(new { ok = true });
});

app.MapGet("/api/me", (HttpContext ctx) =>
{
    var principal = Authenticate(ctx);
    return principal is null
        ? Results.Unauthorized()
        : Results.Json(new { name = principal.Name, role = principal.Role, expiresAt = principal.ExpiresAt });
});

// ---------------------------------------------------------------- dashboard / status

app.MapGet("/api/dashboard", async (HttpContext ctx) =>
{
    if (!Authorized(ctx, out var principal, out var fail))
    {
        return fail!;
    }

    var state = await host.GetStateAsync();
    await using var db = new GameDbContext(dbOptions);
    var accounts = await db.Accounts.CountAsync();
    var characters = await db.Characters.CountAsync();
    var banned = await db.Accounts.CountAsync(a => a.IsBanned);
    var unclaimedMail = await db.Mail.CountAsync(m => !m.IsClaimed);
    var recentAudit = await db.AuditLogs
        .OrderByDescending(a => a.Id)
        .Take(5)
        .Select(a => new { a.OperatorName, a.Action, a.TargetName, a.Reason, a.CreatedAtUtc })
        .ToListAsync();

    // /internal/state carries { status, phase, snapshotsSent, ... }; flatten it for the screen.
    System.Text.Json.JsonElement? hostStatus = state;
    System.Text.Json.JsonElement? phase = null;
    System.Text.Json.JsonElement? extras = null;
    if (state is { ValueKind: System.Text.Json.JsonValueKind.Object } element)
    {
        hostStatus = element.TryGetProperty("status", out var statusElement) ? statusElement : element;
        phase = element.TryGetProperty("phase", out var phaseElement) ? phaseElement : null;
        extras = element;
    }

    return Results.Json(new
    {
        operatorName = principal!.Name,
        role = principal.Role,
        hostOnline = state is not null,
        host = hostStatus,
        phase,
        extras,
        database = new { accounts, characters, banned, unclaimedMail, path = paths.DatabasePath },
        recentAudit,
        serverTime = DateTimeOffset.UtcNow,
        managerUptimeSeconds = (long)(DateTimeOffset.UtcNow - startedAt).TotalSeconds,
    });
});

app.MapGet("/api/status", async (HttpContext ctx) =>
{
    if (!Authorized(ctx, out var principal, out var fail))
    {
        return fail!;
    }

    var state = await host.GetStateAsync();
    await using var db = new GameDbContext(dbOptions);
    var auditCount = await db.AuditLogs.CountAsync();

    return Results.Json(new
    {
        manager = new
        {
            version,
            uptimeSeconds = (long)(DateTimeOffset.UtcNow - startedAt).TotalSeconds,
            databasePath = paths.DatabasePath,
            backupDirectory = paths.BackupDirectory,
            auditCount,
            hostBaseUrl = host.BaseUrl,
        },
        operatorName = principal!.Name,
        role = principal.Role,
        game = state,
    });
});

app.MapGet("/api/items", async (HttpContext ctx) =>
{
    if (!Authorized(ctx, out _, out var fail))
    {
        return fail!;
    }

    await using var db = new GameDbContext(dbOptions);
    var items = await db.Items
        .OrderBy(i => i.Code)
        .Select(i => new { i.Code, i.Name, i.Kind, i.Attack, i.Defense, i.SellPrice })
        .ToListAsync();
    return Results.Json(items);
});

// ---------------------------------------------------------------- accounts and characters

app.MapGet("/api/accounts", async (HttpContext ctx) =>
{
    if (!Authorized(ctx, out _, out var fail))
    {
        return fail!;
    }

    var q = ctx.Request.Query["q"].ToString().Trim();
    await using var db = new GameDbContext(dbOptions);
    var query = db.Accounts.AsQueryable();
    if (q.Length > 0)
    {
        query = query.Where(a => EF.Functions.Like(a.Username, $"%{q}%"));
    }

    var rows = await query
        .OrderByDescending(a => a.Id)
        .Take(100)
        .Select(a => new
        {
            a.Id,
            a.Username,
            a.IsBanned,
            a.BanReason,
            a.CreatedAtUtc,
            a.LastLoginAtUtc,
            characters = a.Characters.Count,
        })
        .ToListAsync();

    return Results.Json(rows);
});

app.MapGet("/api/characters", async (HttpContext ctx) =>
{
    if (!Authorized(ctx, out _, out var fail))
    {
        return fail!;
    }

    var q = ctx.Request.Query["q"].ToString().Trim();
    await using var db = new GameDbContext(dbOptions);
    var query = db.Characters.AsQueryable();
    if (q.Length > 0)
    {
        query = query.Where(c => EF.Functions.Like(c.Name, $"%{q}%"));
    }

    var rows = await query
        .OrderByDescending(c => c.Level)
        .ThenBy(c => c.Name)
        .Take(100)
        .Select(c => new
        {
            c.Id,
            c.Name,
            c.Class,
            c.Level,
            c.Exp,
            c.Hp,
            c.MaxHp,
            c.Gold,
            c.Channel,
            c.X,
            c.Y,
            c.Guild,
            c.AccountId,
            account = c.Account != null ? c.Account.Username : string.Empty,
            c.LastSeenUtc,
        })
        .ToListAsync();

    return Results.Json(rows);
});

app.MapPost("/api/accounts/{id:long}/ban", async (long id, HttpContext ctx) =>
{
    if (!Authorized(ctx, out var principal, out var fail, adminOnly: true))
    {
        return fail!;
    }

    var body = await ctx.Request.ReadFromJsonAsync<BanBody>();
    var result = await ops.BanAsync(principal!, id, body?.Reason ?? string.Empty, body?.Minutes ?? 0, Ip(ctx));
    if (!result.Ok)
    {
        return result.Message.Contains("찾을 수 없습니다")
            ? Results.NotFound(new { error = result.Message })
            : Results.BadRequest(new { error = result.Message });
    }

    var kick = await host.KickAsync(id, "계정이 차단되었습니다");
    logger.LogInformation("ban accountId={AccountId} by={Operator}", id, principal!.Name);
    return Results.Json(new { ok = true, account = result.Message, kicked = kick.Ok, kickMessage = kick.Message });
});

app.MapPost("/api/accounts/{id:long}/unban", async (long id, HttpContext ctx) =>
{
    if (!Authorized(ctx, out var principal, out var fail, adminOnly: true))
    {
        return fail!;
    }

    var body = await ctx.Request.ReadFromJsonAsync<ReasonBody>();
    var result = await ops.UnbanAsync(principal!, id, body?.Reason ?? "해제", ipAddress: Ip(ctx));
    return MapResult(result);
});

app.MapPost("/api/sessions/kick", async (HttpContext ctx) =>
{
    if (!Authorized(ctx, out var principal, out var fail, adminOnly: true))
    {
        return fail!;
    }

    var body = await ctx.Request.ReadFromJsonAsync<KickBody>();
    if (body is null || body.AccountId <= 0)
    {
        return Results.BadRequest(new { error = "accountId가 필요합니다" });
    }

    var reason = string.IsNullOrWhiteSpace(body.Reason) ? "운영자 요청" : body.Reason.Trim();
    var result = await host.KickAsync(body.AccountId, reason);

    await using var db = new GameDbContext(dbOptions);
    var account = await db.Accounts.FirstOrDefaultAsync(a => a.Id == body.AccountId);
    await AuditAsync(db, principal!, "kick", "account", body.AccountId.ToString(), account?.Username ?? "?", reason,
        result.Ok ? "세션 종료" : result.Message);
    await db.SaveChangesAsync();

    return Results.Json(new { ok = result.Ok, message = result.Message });
});

// ---------------------------------------------------------------- items, mail, announcements

app.MapPost("/api/grant", async (HttpContext ctx) =>
{
    if (!Authorized(ctx, out var principal, out var fail, adminOnly: true))
    {
        return fail!;
    }

    var body = await ctx.Request.ReadFromJsonAsync<GrantBody>();
    if (body is null)
    {
        return Results.BadRequest(new { error = "요청 본문이 없습니다" });
    }

    var result = await ops.GrantAsync(principal!, body.CharacterName, body.ItemCode, body.Quantity, body.Gold, body.Reason ?? string.Empty, Ip(ctx));
    if (result.Ok)
    {
        logger.LogInformation("grant character={Character} by={Operator}", body.CharacterName, principal!.Name);
    }

    return MapResult(result);
});

app.MapPost("/api/announce", async (HttpContext ctx) =>
{
    if (!Authorized(ctx, out var principal, out var fail))
    {
        return fail!;
    }

    var body = await ctx.Request.ReadFromJsonAsync<AnnounceBody>();
    var text = (body?.Text ?? string.Empty).Trim();
    if (text.Length < 2)
    {
        return Results.BadRequest(new { error = "공지 내용을 2자 이상 입력하세요" });
    }

    await using var db = new GameDbContext(dbOptions);
    db.Announcements.Add(new Announcement { Text = text, CreatedBy = principal!.Name, CreatedAtUtc = DateTime.UtcNow });
    await AuditAsync(db, principal!, "announce", "server", "0", "전체", "-", text, Ip(ctx));
    await db.SaveChangesAsync();

    var broadcast = await host.AnnounceAsync(text);
    return Results.Json(new { ok = true, broadcast = broadcast.Ok, message = broadcast.Message });
});

app.MapPost("/api/mail", async (HttpContext ctx) =>
{
    if (!Authorized(ctx, out var principal, out var fail))
    {
        return fail!;
    }

    var body = await ctx.Request.ReadFromJsonAsync<MailBody>();
    if (body is null || string.IsNullOrWhiteSpace(body.CharacterName) || string.IsNullOrWhiteSpace(body.Subject))
    {
        return Results.BadRequest(new { error = "캐릭터 이름과 제목이 필요합니다" });
    }

    await using var db = new GameDbContext(dbOptions);
    var character = await db.Characters.FirstOrDefaultAsync(c => c.Name == body.CharacterName.Trim());
    if (character is null)
    {
        return Results.NotFound(new { error = "캐릭터를 찾을 수 없습니다" });
    }

    long? itemId = null;
    if (!string.IsNullOrWhiteSpace(body.ItemCode))
    {
        var item = await db.Items.FirstOrDefaultAsync(i => i.Code == body.ItemCode.Trim());
        if (item is null)
        {
            return Results.NotFound(new { error = $"아이템 코드 '{body.ItemCode}'를 찾을 수 없습니다" });
        }

        itemId = item.Id;
    }

    var mail = new Mail
    {
        CharacterId = character.Id,
        Subject = body.Subject.Trim(),
        Body = body.Body ?? string.Empty,
        ItemId = itemId,
        ItemQuantity = itemId is null ? 0 : Math.Clamp(body.Quantity <= 0 ? 1 : body.Quantity, 1, 999),
        Gold = Math.Clamp(body.Gold, 0, 1_000_000_000),
        SentBy = principal!.Name,
        CreatedAtUtc = DateTime.UtcNow,
    };

    db.Mail.Add(mail);
    await AuditAsync(db, principal!, "mail", "character", character.Id.ToString(), character.Name,
        body.Subject.Trim(), $"우편 발송 · 아이템={body.ItemCode ?? "-"} · 골드={mail.Gold}", Ip(ctx));
    await db.SaveChangesAsync();
    return Results.Json(new { ok = true, mailId = mail.Id, character = character.Name });
});

// ---------------------------------------------------------------- audit

app.MapGet("/api/audit", async (HttpContext ctx) =>
{
    if (!Authorized(ctx, out _, out var fail))
    {
        return fail!;
    }

    var operatorName = ctx.Request.Query["operator"].ToString().Trim();
    var target = ctx.Request.Query["target"].ToString().Trim();
    var fromText = ctx.Request.Query["from"].ToString().Trim();
    var toText = ctx.Request.Query["to"].ToString().Trim();
    var limit = int.TryParse(ctx.Request.Query["limit"], out var parsedLimit) ? Math.Clamp(parsedLimit, 1, 500) : 100;

    await using var db = new GameDbContext(dbOptions);
    var query = db.AuditLogs.AsQueryable();

    if (operatorName.Length > 0)
    {
        query = query.Where(a => a.OperatorName == operatorName);
    }

    if (target.Length > 0)
    {
        query = query.Where(a => a.TargetName.Contains(target) || a.TargetId == target);
    }

    if (DateTime.TryParse(fromText, out var fromDate))
    {
        query = query.Where(a => a.CreatedAtUtc >= fromDate.ToUniversalTime());
    }

    if (DateTime.TryParse(toText, out var toDate))
    {
        var to = toDate.Date.AddDays(1).ToUniversalTime();
        query = query.Where(a => a.CreatedAtUtc < to);
    }

    var rows = await query
        .OrderByDescending(a => a.Id)
        .Take(limit)
        .Select(a => new
        {
            a.Id,
            a.OperatorName,
            a.OperatorRole,
            a.Action,
            a.TargetType,
            a.TargetId,
            a.TargetName,
            a.Reason,
            a.Detail,
            a.CreatedAtUtc,
            a.IpAddress,
            a.Result,
        })
        .ToListAsync();

    return Results.Json(rows);
});

// ---------------------------------------------------------------- backup and restore

app.MapPost("/api/backup", async (HttpContext ctx) =>
{
    if (!Authorized(ctx, out var principal, out var fail, adminOnly: true))
    {
        return fail!;
    }

    var result = await ops.BackupAsync(principal!);
    return MapResult(result);
});

app.MapGet("/api/backups", (HttpContext ctx) =>
{
    if (!Authorized(ctx, out _, out var fail))
    {
        return fail!;
    }

    var files = ops.ListBackups().Select(f => new { name = f.Name, sizeBytes = f.SizeBytes, modifiedUtc = f.ModifiedUtc }).ToList();
    return Results.Json(files);
});

app.MapPost("/api/restore", async (HttpContext ctx) =>
{
    if (!Authorized(ctx, out var principal, out var fail, adminOnly: true))
    {
        return fail!;
    }

    var body = await ctx.Request.ReadFromJsonAsync<RestoreBody>();
    var file = Path.GetFileName((body?.File ?? string.Empty).Trim());
    if (file.Length == 0)
    {
        return Results.BadRequest(new { error = "백업 파일 이름이 필요합니다" });
    }

    var source = Path.Combine(paths.BackupDirectory, file);
    if (!File.Exists(source))
    {
        return Results.NotFound(new { error = "백업 파일을 찾을 수 없습니다" });
    }

    Microsoft.Data.Sqlite.SqliteConnection.ClearAllPools();
    File.Copy(source, paths.DatabasePath, overwrite: true);

    await using var db = new GameDbContext(dbOptions);
    GameDatabase.ApplyPragmas(db);
    await AuditAsync(db, principal!, "restore", "database", "0", file, body?.Reason ?? "복구", file, Ip(ctx));
    await db.SaveChangesAsync();

    logger.LogWarning("database restored from {File} by {Operator}", file, principal!.Name);
    return Results.Json(new { ok = true, restored = file, note = "실행 중인 게임 서버는 재시작해야 복구 내용이 반영됩니다" });
});

app.Run();

// ---------------------------------------------------------------- helpers

AdminPrincipal? Authenticate(HttpContext context)
{
    var header = context.Request.Headers.Authorization.ToString();
    var token = header.StartsWith("Bearer ", StringComparison.OrdinalIgnoreCase)
        ? header[7..].Trim()
        : context.Request.Query["token"].ToString();
    return tokens.Resolve(token);
}

bool Authorized(HttpContext context, out AdminPrincipal? principal, out IResult? failure, bool adminOnly = false)
{
    principal = Authenticate(context);
    failure = null;

    switch (AdminPolicy.Check(principal, adminOnly))
    {
        case AdminPolicy.Unauthorized:
            failure = Results.Json(new { error = "로그인이 필요합니다" }, statusCode: AdminPolicy.Unauthorized);
            return false;
        case AdminPolicy.Forbidden:
            failure = Results.Json(new { error = "admin 역할이 필요합니다", role = principal?.Role }, statusCode: AdminPolicy.Forbidden);
            return false;
        default:
            return true;
    }
}

IResult MapResult(OperationResult result)
{
    if (result.Ok)
    {
        return Results.Json(new { ok = true, message = result.Message, data = result.Data });
    }

    if (result.Message.Contains("찾을 수 없습니다"))
    {
        return Results.NotFound(new { error = result.Message });
    }

    return Results.BadRequest(new { error = result.Message });
}

async Task AuditAsync(GameDbContext db, AdminPrincipal principal, string action, string targetType, string targetId,
    string targetName, string reason, string detail, string ip = "")
{
    ManagerOperations.AddAudit(db, principal, action, targetType, targetId, targetName, reason, detail, ip);
    await Task.CompletedTask;
}

string Ip(HttpContext ctx) => ctx.Connection.RemoteIpAddress?.ToString() ?? string.Empty;

internal sealed record LoginBody(string Name, string Password);

internal sealed record ReasonBody(string? Reason);

internal sealed record BanBody(string? Reason, int? Minutes);

internal sealed record KickBody(long AccountId, string? Reason);

internal sealed record GrantBody(string CharacterName, string? ItemCode, int Quantity, long Gold, string? Reason);

internal sealed record AnnounceBody(string Text);

internal sealed record MailBody(string CharacterName, string Subject, string? Body, string? ItemCode, int Quantity, long Gold);

internal sealed record RestoreBody(string File, string? Reason);

internal sealed class OperatorSeedConfig
{
    public string Name { get; set; } = string.Empty;
    public string Password { get; set; } = string.Empty;
    public string Role { get; set; } = "GM";
}

