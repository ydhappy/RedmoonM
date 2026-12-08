using System.Net;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Logging;
using RedmoonM.Persistence;
using RedmoonM.Persistence.Entities;
using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using RedmoonM.Server.Catalogs;
using RedmoonM.Server.Gm;
using RedmoonM.Server.Stats;

namespace RedmoonM.Server;

/// <summary>Result of one in-game administrator command.</summary>
public sealed record GmOutcome(bool Ok, ErrorCode Code, string Message, string Command, string Detail);

/// <summary>
/// In-game administrator commands (the // panel). The parser, the command table with its access
/// levels and the checks live here; every write is written to the same append-only hash-chained
/// audit log the manager console uses, including the operator's IP and the outcome.
/// </summary>
public sealed partial class GameCore
{
    /// <summary>How long an operator may wait for the //reply before the client shows a timeout.</summary>
    public const int GmReplyMilliseconds = 500;

    public CatalogReloader Reloader { get; private set; } = new("seed");

    public void ConfigureSeedDirectory(string directory) => Reloader = new CatalogReloader(directory);

    // ---------------------------------------------------------------- dispatcher

    /// <summary>Entry point for the GmCommand opcode and for chat lines that start with //.</summary>
    public async Task<GmOutcome> ExecuteGmCommandAsync(GameSession session, GmCommandRequest request, CancellationToken ct = default)
    {
        var invocation = GmCommandTable.Parse(request.Text);
        if (invocation is null)
        {
            return GmReply(session, new GmOutcome(false, ErrorCode.BadRequest, "명령이 비어 있습니다", string.Empty, string.Empty));
        }

        var definition = GmCommandTable.Find(invocation.Name);
        if (definition is null)
        {
            return GmReply(session, new GmOutcome(false, ErrorCode.BadRequest,
                $"알 수 없는 명령입니다: {invocation.Name} (//help)", invocation.Name, string.Empty));
        }

        var level = (byte)Math.Clamp(session.GmLevel, 0, 3);
        if (level < definition.MinLevel)
        {
            await AuditAsync(session, definition, invocation, "denied",
                $"권한 부족: 필요 {AccessLevels.Name(definition.MinLevel)} / 보유 {AccessLevels.Name(level)}", ct);
            return GmReply(session, new GmOutcome(false, ErrorCode.GmOnly,
                $"권한이 부족합니다: {definition.Name} 은(는) {AccessLevels.Name(definition.MinLevel)} 이상",
                definition.Name, string.Empty));
        }

        if (!session.InWorld || session.Player is null || session.Entity is null)
        {
            return GmReply(session, new GmOutcome(false, ErrorCode.NotInWorld, "월드에 진입한 뒤 사용할 수 있습니다",
                definition.Name, string.Empty));
        }

        if (definition.RequiresReason && invocation.Tail(ReasonIndex(definition)).Length < 2)
        {
            await AuditAsync(session, definition, invocation, "denied", "사유 누락", ct);
            return GmReply(session, new GmOutcome(false, ErrorCode.BadRequest,
                $"사유가 필요합니다. 사용법: {definition.Usage}", definition.Name, string.Empty));
        }

        if (definition.RequiresTarget && invocation.Arg(0).Length == 0)
        {
            return GmReply(session, new GmOutcome(false, ErrorCode.BadRequest,
                $"대상을 지정하세요. 사용법: {definition.Usage}", definition.Name, string.Empty));
        }

        try
        {
            GmOutcome outcome = definition.Name switch
            {
                "help" => Help(session, invocation),
                "who" => Who(session),
                "char" => await CharacterInfoAsync(session, invocation, ct),
                "item" => ItemInfo(session, invocation),
                "stat" => ServerInfo(session),
                "goto" => GotoPlayer(session, invocation),
                "recall" => Recall(session, invocation),
                "teleport" => Teleport(session, invocation),
                "unstuck" => await UnstuckAsync(session, invocation, ct),
                "give" => await GiveAsync(session, invocation, ct),
                "gold" => await GoldAsync(session, invocation, ct),
                "take" => await TakeAsync(session, invocation, ct),
                "kick" => await KickAsync(session, invocation, ct),
                "ban" => await BanAsync(session, invocation, ct),
                "unban" => await UnbanAsync(session, invocation, ct),
                "announce" => await AnnounceAsync(session, invocation, ct),
                "maintenance" or "phase" => await MaintenanceAsync(session, invocation, ct),
                "reload" => await ReloadAsync(session, invocation, ct),
                "spawn" => Spawn(session, invocation),
                "kill" => await KillAsync(session, invocation, ct),
                "heal" => await HealAsync(session, invocation, ct),
                _ => new GmOutcome(false, ErrorCode.NotImplemented, "아직 구현되지 않은 명령입니다", definition.Name, string.Empty),
            };

            if (definition.Writes)
            {
                await AuditAsync(session, definition, invocation, outcome.Ok ? "ok" : "failed", outcome.Message, ct);
            }

            return GmReply(session, outcome);
        }
        catch (Exception ex)
        {
            _logger?.LogError(ex, "gm command failed command={Command} operator={Operator}", invocation.Name, session.AccountName);
            await AuditAsync(session, definition, invocation, "failed", ex.Message, ct);
            return GmReply(session, new GmOutcome(false, ErrorCode.InternalError, "명령 실행 중 오류가 발생했습니다",
                definition.Name, ex.Message));
        }
    }

    /// <summary>Index of the first argument that belongs to the free-text reason.</summary>
    private static int ReasonIndex(GmCommandDefinition definition) => definition.Name switch
    {
        "give" or "take" => 3,
        "gold" => 2,
        "ban" => 2,
        "unban" => 1,
        _ => 0,
    };

    private GmOutcome GmReply(GameSession session, GmOutcome outcome)
    {
        var text = outcome.Ok ? outcome.Message : $"✗ {outcome.Message}";
        Send(session, Opcode.ChatDelivered, new ChatDelivered(ChatScopes.System, "운영자",
            session.Player?.Name ?? string.Empty, text, ServerMetrics.NowMs()).Encode());
        session.PendingEvents.Add($"[GM] {text}");
        if (!outcome.Ok && outcome.Code is not ErrorCode.None)
        {
            SendError(session, outcome.Code, Opcode.GmCommand, outcome.Message);
        }

        return outcome;
    }

    // ---------------------------------------------------------------- audit

    private async Task AuditAsync(GameSession session, GmCommandDefinition definition, GmInvocation invocation,
        string result, string detail, CancellationToken ct)
    {
        var target = invocation.Arg(0);
        await AuditAsync(session.AccountName, session.GmLevel, $"gm_{definition.Name}", "character",
            session.Player?.CharacterId.ToString() ?? "0", target.Length > 0 ? target : session.Player?.Name ?? "?",
            reason: invocation.Name is "give" or "take" or "gold" or "ban" or "unban"
                ? invocation.Tail(ReasonIndex(definition))
                : "-",
            detail: $"{invocation.Raw} → {detail}",
            ipAddress: RemoteIp(session),
            result: result, ct);
    }

    /// <summary>IP part of the session's remote endpoint, for the audit trail.</summary>
    internal static string RemoteIp(GameSession session)
    {
        var endpoint = session.Transport.RemoteEndPoint;
        if (string.IsNullOrEmpty(endpoint))
        {
            return string.Empty;
        }

        if (Uri.TryCreate(endpoint, UriKind.Absolute, out var uri))
        {
            return uri.Host;
        }

        var separator = endpoint.LastIndexOf(':');
        var host = separator > 0 ? endpoint[..separator] : endpoint;
        return IPAddress.TryParse(host.Trim('[', ']'), out var ip) ? ip.ToString() : host;
    }

    // ---------------------------------------------------------------- read-only commands

    private GmOutcome Help(GameSession session, GmInvocation invocation)
    {
        var level = (byte)Math.Clamp(session.GmLevel, 0, 3);
        var filter = invocation.Arg(0);
        var commands = GmCommandTable.VisibleTo(level)
            .Where(c => filter.Length == 0 || c.Name.Contains(filter, StringComparison.OrdinalIgnoreCase))
            .ToList();

        var text = string.Join(" · ", commands.Select(c => $"{c.Usage}({AccessLevels.Name(c.MinLevel)})"));
        return new GmOutcome(true, ErrorCode.None, text.Length == 0 ? "해당 명령이 없습니다" : text, "help", string.Empty);
    }

    private GmOutcome Who(GameSession session)
    {
        var rows = Sessions
            .Where(s => s.InWorld && s.Player is not null)
            .OrderBy(s => s.Player!.Name)
            .Select(s => $"{s.Player!.Name}(Lv{s.Player.Level},{ClassCatalog.ById(s.Player.Class).Name})")
            .ToList();

        return new GmOutcome(true, ErrorCode.None,
            rows.Count == 0 ? "접속자가 없습니다" : $"접속 {rows.Count}명: {string.Join(", ", rows)}", "who", string.Empty);
    }

    private async Task<GmOutcome> CharacterInfoAsync(GameSession session, GmInvocation invocation, CancellationToken ct)
    {
        var name = invocation.Arg(0);
        var online = FindSessionByName(name);
        await using var db = new GameDbContext(_dbOptions);
        var row = await db.Characters.FirstOrDefaultAsync(c => c.Name == name, ct);
        if (row is null)
        {
            return new GmOutcome(false, ErrorCode.CharacterNotFound, $"'{name}' 캐릭터를 찾을 수 없습니다", "char", string.Empty);
        }

        var equipped = await db.Inventory.CountAsync(i => i.CharacterId == row.Id && i.EquipSlot != string.Empty, ct);
        var items = await db.Inventory.CountAsync(i => i.CharacterId == row.Id, ct);
        var skills = await db.CharacterSkills.CountAsync(s => s.CharacterId == row.Id, ct);
        var position = online?.Entity is { } entity ? $"{entity.X},{entity.Y}" : $"{row.X},{row.Y}";
        var hp = online?.Entity?.Hp ?? row.Hp;

        var detail = $"{row.Name} Lv{row.Level} {ClassCatalog.ById(row.Class).Name} · HP {hp}/{row.MaxHp} · 좌표 {position} · " +
                     $"골드 {row.Gold} · 명성 {row.Honor} · 길드 {(string.IsNullOrEmpty(row.Guild) ? "-" : row.Guild)} · " +
                     $"장비 {equipped} · 소지 {items} · 스킬 {skills} · 접속 {(online is not null ? "온라인" : "오프라인")}";
        return new GmOutcome(true, ErrorCode.None, detail, "char", detail);
    }

    private GmOutcome ItemInfo(GameSession session, GmInvocation invocation)
    {
        var query = invocation.Arg(0);
        var item = ItemCatalog.Find(query) ??
                   ItemCatalog.All.FirstOrDefault(i => i.Name.Contains(query, StringComparison.OrdinalIgnoreCase));
        if (item is null)
        {
            return new GmOutcome(false, ErrorCode.ItemNotFound, $"'{query}' 아이템을 찾을 수 없습니다", "item", string.Empty);
        }

        var step = EnhancementTable.Step(Math.Min(EnhancementTable.MaxLevel, 1));
        var detail = $"{item.Code} {item.Name} · {item.Grade} · {item.Slot} · 필요 Lv{item.RequiredLevel} · " +
                     $"공격 {item.Attack} 방어 {item.Defense} · 가격 {item.Price} · 강화 +1 성공 {step.SuccessRate}%";
        return new GmOutcome(true, ErrorCode.None, detail, "item", detail);
    }

    private GmOutcome ServerInfo(GameSession session)
    {
        var status = GetStatus();
        var detail = $"TPS {status.Tps:0.##} · 틱 {status.TickMs:0.###}ms · 접속 {status.OnlinePlayers}명 · 연결 {status.Connections} · " +
                     $"프레임 in/out {Metrics.TotalFramesIn}/{Metrics.TotalFramesOut} · 스냅샷 {Metrics.TotalSnapshots} · " +
                     $"패킷오류 {Metrics.TotalPacketErrors} · 재접속 {Metrics.TotalReconnects} · 상태 {Phase}";
        return new GmOutcome(true, ErrorCode.None, detail, "stat", detail);
    }

    // ---------------------------------------------------------------- movement

    private GmOutcome GotoPlayer(GameSession session, GmInvocation invocation)
    {
        var target = FindSessionByName(invocation.Arg(0));
        if (target?.Entity is null)
        {
            return new GmOutcome(false, ErrorCode.TargetNotFound, "대상이 접속 중이 아닙니다", "goto", string.Empty);
        }

        lock (_worldGate)
        {
            World.Teleport(session.Entity!, target.Entity.X, target.Entity.Y);
        }

        session.Player!.X = session.Entity!.X;
        session.Player.Y = session.Entity.Y;
        return new GmOutcome(true, ErrorCode.None, $"{target.Player!.Name} 위치 {session.Player.X},{session.Player.Y} 로 이동", "goto", string.Empty);
    }

    private GmOutcome Recall(GameSession session, GmInvocation invocation)
    {
        var target = FindSessionByName(invocation.Arg(0));
        if (target?.Entity is null)
        {
            return new GmOutcome(false, ErrorCode.TargetNotFound, "대상이 접속 중이 아닙니다", "recall", string.Empty);
        }

        if (target.Player!.CharacterId == session.Player!.CharacterId)
        {
            return new GmOutcome(false, ErrorCode.BadRequest, "자기 자신은 소환할 수 없습니다", "recall", string.Empty);
        }

        var x = invocation.IntArg(1);
        var y = invocation.IntArg(2);
        lock (_worldGate)
        {
            var fallbackX = session.Entity!.X;
            var fallbackY = session.Entity.Y;
            World.Teleport(target.Entity, x == int.MinValue ? fallbackX : x, y == int.MinValue ? fallbackY : y);
        }

        target.Player.X = target.Entity.X;
        target.Player.Y = target.Entity.Y;
        target.PendingEvents.Add("운영자에 의해 소환되었습니다");
        return new GmOutcome(true, ErrorCode.None, $"{target.Player.Name} 소환 → {target.Entity.X},{target.Entity.Y}", "recall", string.Empty);
    }

    private GmOutcome Teleport(GameSession session, GmInvocation invocation)
    {
        var x = invocation.IntArg(0);
        var y = invocation.IntArg(1);
        if (x == int.MinValue || y == int.MinValue)
        {
            return new GmOutcome(false, ErrorCode.BadRequest, "사용법: //teleport <x> <y>", "teleport", string.Empty);
        }

        lock (_worldGate)
        {
            World.Teleport(session.Entity!, x, y);
        }

        session.Player!.X = session.Entity!.X;
        session.Player.Y = session.Entity.Y;
        return new GmOutcome(true, ErrorCode.None, $"이동 → {session.Player.X},{session.Player.Y}", "teleport", string.Empty);
    }

    private Task<GmOutcome> UnstuckAsync(GameSession session, GmInvocation invocation, CancellationToken ct)
    {
        var target = FindSessionByName(invocation.Arg(0));
        if (target?.Entity is null)
        {
            return Task.FromResult(new GmOutcome(false, ErrorCode.TargetNotFound, "대상이 접속 중이 아닙니다", "unstuck", string.Empty));
        }

        lock (_worldGate)
        {
            World.Teleport(target.Entity, World.Map.Width / 2, World.Map.Height / 2);
        }

        target.Player!.X = target.Entity.X;
        target.Player.Y = target.Entity.Y;
        target.PendingEvents.Add("운영자에 의해 마을로 이동했습니다");
        return Task.FromResult(new GmOutcome(true, ErrorCode.None,
            $"{target.Player.Name} → 마을 중앙 {target.Entity.X},{target.Entity.Y}", "unstuck", string.Empty));
    }

    // ---------------------------------------------------------------- grants

    private async Task<GmOutcome> GiveAsync(GameSession session, GmInvocation invocation, CancellationToken ct)
    {
        var targetName = invocation.Arg(0);
        var code = invocation.Arg(1);
        var quantity = invocation.IntArg(2);
        var reason = invocation.Tail(3);

        var item = ItemCatalog.Find(code) ?? ItemCatalog.All.FirstOrDefault(i => i.Name == code);
        if (item is null)
        {
            return new GmOutcome(false, ErrorCode.ItemNotFound, $"아이템 '{code}' 를 찾을 수 없습니다", "give", string.Empty);
        }

        if (quantity <= 0)
        {
            return new GmOutcome(false, ErrorCode.BadRequest, "수량은 1 이상이어야 합니다", "give", string.Empty);
        }

        if (quantity > GmCommandTable.MaxItemsPerCommand)
        {
            return new GmOutcome(false, ErrorCode.BadRequest,
                $"1회 지급 상한은 {GmCommandTable.MaxItemsPerCommand}개입니다 (요청 {quantity})", "give", string.Empty);
        }

        await using var db = new GameDbContext(_dbOptions);
        var character = await db.Characters.FirstOrDefaultAsync(c => c.Name == targetName, ct);
        if (character is null)
        {
            return new GmOutcome(false, ErrorCode.CharacterNotFound, $"'{targetName}' 캐릭터를 찾을 수 없습니다", "give", string.Empty);
        }

        var online = FindSessionByName(targetName);
        if (online is not null)
        {
            var (ok, error, message, _) = await AddItemAsync(db, character.Id, item.Code, quantity, ct);
            if (!ok)
            {
                return new GmOutcome(false, error, message, "give", string.Empty);
            }

            await db.SaveChangesAsync(ct);
            online.PendingEvents.Add($"운영자 지급: {item.Name} x{quantity}");
            await SendInventoryUpdate(online, db, $"운영자 지급: {item.Name} x{quantity}", ct);
            return new GmOutcome(true, ErrorCode.None,
                $"{targetName} 에게 {item.Name} x{quantity} 지급 ({reason})", "give", "online");
        }

        // Offline target: deliver by mail so nothing is lost.
        var mail = new Mail
        {
            CharacterId = character.Id,
            Subject = $"운영자 지급: {item.Name} x{quantity}",
            Body = $"사유: {reason}",
            ItemId = (await db.Items.FirstAsync(i => i.Code == item.Code, ct)).Id,
            ItemQuantity = quantity,
            SentBy = session.Player!.Name,
            CreatedAtUtc = DateTime.UtcNow,
            ExpiresAtUtc = DateTime.UtcNow.AddDays(_options.MailExpiryDays),
        };
        db.Mail.Add(mail);
        await db.SaveChangesAsync(ct);
        return new GmOutcome(true, ErrorCode.None,
            $"{targetName} 오프라인 → 우편 발급 ({item.Name} x{quantity}, 사유 {reason})", "give", "mail");
    }

    private async Task<GmOutcome> GoldAsync(GameSession session, GmInvocation invocation, CancellationToken ct)
    {
        var targetName = invocation.Arg(0);
        var amount = invocation.LongArg(1);
        var reason = invocation.Tail(2);

        if (amount == long.MinValue || amount == 0)
        {
            return new GmOutcome(false, ErrorCode.BadRequest, "액수를 지정하세요(음수는 차감)", "gold", string.Empty);
        }

        if (Math.Abs(amount) > GmCommandTable.MaxGoldPerCommand)
        {
            return new GmOutcome(false, ErrorCode.BadRequest,
                $"1회 처리 상한은 {GmCommandTable.MaxGoldPerCommand} 골드입니다 (요청 {amount})", "gold", string.Empty);
        }

        await using var db = new GameDbContext(_dbOptions);
        var character = await db.Characters.FirstOrDefaultAsync(c => c.Name == targetName, ct);
        if (character is null)
        {
            return new GmOutcome(false, ErrorCode.CharacterNotFound, $"'{targetName}' 캐릭터를 찾을 수 없습니다", "gold", string.Empty);
        }

        if (character.Gold + amount < 0)
        {
            return new GmOutcome(false, ErrorCode.NotEnoughGold, $"{targetName} 의 보유 골드가 부족합니다 ({character.Gold})", "gold", string.Empty);
        }

        character.Gold += amount;
        await db.SaveChangesAsync(ct);

        var online = FindSessionByName(targetName);
        if (online?.Player is not null)
        {
            online.Player.Gold = character.Gold;
            Send(online, Opcode.StatUpdate, BuildStatUpdate(online).Encode());
        }

        return new GmOutcome(true, ErrorCode.None,
            $"{targetName} 골드 {amount:+#;-#;0} → {character.Gold} ({reason})", "gold", online is not null ? "online" : "offline");
    }

    private async Task<GmOutcome> TakeAsync(GameSession session, GmInvocation invocation, CancellationToken ct)
    {
        var targetName = invocation.Arg(0);
        var code = invocation.Arg(1);
        var quantity = invocation.IntArg(2);
        var reason = invocation.Tail(3);

        var item = ItemCatalog.Find(code) ?? ItemCatalog.All.FirstOrDefault(i => i.Name == code);
        if (item is null)
        {
            return new GmOutcome(false, ErrorCode.ItemNotFound, $"아이템 '{code}' 를 찾을 수 없습니다", "take", string.Empty);
        }

        if (quantity <= 0 || quantity > GmCommandTable.MaxItemsPerCommand)
        {
            return new GmOutcome(false, ErrorCode.BadRequest, $"수량은 1~{GmCommandTable.MaxItemsPerCommand} 입니다", "take", string.Empty);
        }

        await using var db = new GameDbContext(_dbOptions);
        var character = await db.Characters.FirstOrDefaultAsync(c => c.Name == targetName, ct);
        if (character is null)
        {
            return new GmOutcome(false, ErrorCode.CharacterNotFound, $"'{targetName}' 캐릭터를 찾을 수 없습니다", "take", string.Empty);
        }

        if (!await RemoveItemAsync(db, character.Id, item.Code, quantity, ct))
        {
            return new GmOutcome(false, ErrorCode.NotEnoughItem, $"{targetName} 이(가) 해당 아이템을 충분히 가지고 있지 않습니다", "take", string.Empty);
        }

        await db.SaveChangesAsync(ct);
        var online = FindSessionByName(targetName);
        if (online is not null)
        {
            online.PendingEvents.Add($"운영자 회수: {item.Name} x{quantity}");
            await SendInventoryUpdate(online, db, $"운영자 회수: {item.Name} x{quantity}", ct);
        }

        return new GmOutcome(true, ErrorCode.None, $"{targetName} 에서 {item.Name} x{quantity} 회수 ({reason})", "take", string.Empty);
    }

    // ---------------------------------------------------------------- sanctions

    private Task<GmOutcome> KickAsync(GameSession session, GmInvocation invocation, CancellationToken ct)
    {
        var targetName = invocation.Arg(0);
        if (string.Equals(targetName, session.Player!.Name, StringComparison.Ordinal))
        {
            return Task.FromResult(new GmOutcome(false, ErrorCode.BadRequest, "자기 자신은 강제 종료할 수 없습니다", "kick", string.Empty));
        }

        var target = FindSessionByName(targetName);
        if (target is null)
        {
            return Task.FromResult(new GmOutcome(false, ErrorCode.TargetNotFound, "대상이 접속 중이 아닙니다", "kick", string.Empty));
        }

        var reason = invocation.Tail(1);
        Disconnect(target, reason.Length > 0 ? reason : "운영자에 의해 접속이 종료되었습니다");
        return Task.FromResult(new GmOutcome(true, ErrorCode.None, $"{targetName} 접속 종료", "kick", string.Empty));
    }

    private async Task<GmOutcome> BanAsync(GameSession session, GmInvocation invocation, CancellationToken ct)
    {
        var targetName = invocation.Arg(0);
        var minutes = invocation.IntArg(1);
        var reason = invocation.Tail(2);

        if (minutes == int.MinValue || minutes < 0)
        {
            return new GmOutcome(false, ErrorCode.BadRequest, "차단 시간(분)을 지정하세요. 0 = 영구", "ban", string.Empty);
        }

        await using var db = new GameDbContext(_dbOptions);
        var character = await db.Characters.FirstOrDefaultAsync(c => c.Name == targetName, ct);
        if (character is null)
        {
            return new GmOutcome(false, ErrorCode.CharacterNotFound, $"'{targetName}' 캐릭터를 찾을 수 없습니다", "ban", string.Empty);
        }

        if (character.AccountId == session.AccountId)
        {
            return new GmOutcome(false, ErrorCode.BadRequest, "자기 자신(같은 계정)은 차단할 수 없습니다", "ban", string.Empty);
        }

        var account = await db.Accounts.FirstAsync(a => a.Id == character.AccountId, ct);
        account.IsBanned = true;
        account.BanReason = reason;
        account.BanUntilUtc = minutes == 0 ? null : DateTime.UtcNow.AddMinutes(minutes);
        await db.SaveChangesAsync(ct);

        KickAccount(account.Id, $"차단: {reason}");
        var until = account.BanUntilUtc is null ? "영구" : $"{minutes}분";
        return new GmOutcome(true, ErrorCode.None, $"{targetName}({account.Username}) 차단 {until} · {reason}", "ban", string.Empty);
    }

    private async Task<GmOutcome> UnbanAsync(GameSession session, GmInvocation invocation, CancellationToken ct)
    {
        var targetName = invocation.Arg(0);
        var reason = invocation.Tail(1);

        await using var db = new GameDbContext(_dbOptions);
        var character = await db.Characters.FirstOrDefaultAsync(c => c.Name == targetName, ct);
        if (character is null)
        {
            return new GmOutcome(false, ErrorCode.CharacterNotFound, $"'{targetName}' 캐릭터를 찾을 수 없습니다", "unban", string.Empty);
        }

        var account = await db.Accounts.FirstAsync(a => a.Id == character.AccountId, ct);
        if (!account.IsBanned)
        {
            return new GmOutcome(true, ErrorCode.None, $"{account.Username} 은(는) 차단 상태가 아닙니다", "unban", string.Empty);
        }

        account.IsBanned = false;
        account.BanReason = string.Empty;
        account.BanUntilUtc = null;
        await db.SaveChangesAsync(ct);
        return new GmOutcome(true, ErrorCode.None, $"{account.Username} 차단 해제 ({reason})", "unban", string.Empty);
    }

    // ---------------------------------------------------------------- operations

    private async Task<GmOutcome> AnnounceAsync(GameSession session, GmInvocation invocation, CancellationToken ct)
    {
        var text = invocation.Tail(0);
        if (text.Length < 2)
        {
            return new GmOutcome(false, ErrorCode.BadRequest, "사용법: //announce <문구>", "announce", string.Empty);
        }

        BroadcastSystemMessage(text);
        await using var db = new GameDbContext(_dbOptions);
        db.Announcements.Add(new Announcement
        {
            Text = text.Length > 500 ? text[..500] : text,
            CreatedBy = session.Player!.Name,
            CreatedAtUtc = DateTime.UtcNow,
        });
        await db.SaveChangesAsync(ct);
        return new GmOutcome(true, ErrorCode.None, $"공지 방송: {text}", "announce", text);
    }

    private async Task<GmOutcome> MaintenanceAsync(GameSession session, GmInvocation invocation, CancellationToken ct)
    {
        var mode = invocation.Arg(0).ToLowerInvariant();
        ServerPhase phase;
        switch (mode)
        {
            case "on":
            case "maintenance":
                phase = ServerPhase.Maintenance;
                break;
            case "off":
            case "online":
                phase = ServerPhase.Online;
                break;
            case "drain":
            case "draining":
                phase = ServerPhase.Draining;
                break;
            default:
                return new GmOutcome(false, ErrorCode.BadRequest, "사용법: //maintenance <on|off|drain>", "maintenance", string.Empty);
        }

        await SetPhaseAsync(phase, session.AccountName, ct);

        if (phase == ServerPhase.Maintenance)
        {
            foreach (var other in Sessions.Where(s => s.InWorld && s.Player?.CharacterId != session.Player!.CharacterId).ToList())
            {
                Disconnect(other, "서버 점검으로 접속이 종료됩니다");
            }
        }

        return new GmOutcome(true, ErrorCode.None, $"서버 상태 → {phase}", "maintenance", mode);
    }

    private async Task<GmOutcome> ReloadAsync(GameSession session, GmInvocation invocation, CancellationToken ct)
    {
        var what = invocation.Arg(0).ToLowerInvariant();
        ReloadResult result = what switch
        {
            "items" => Reloader.ReloadItems(),
            "skills" => Reloader.ReloadSkills(),
            "seed" => Reloader.ReloadAll(),
            "drops" => Reloader.ValidateDrops(_templates),
            _ => ReloadResult.Fail("사용법: //reload <items|skills|seed|drops>"),
        };

        if (result.Success && what is "items" or "seed")
        {
            await using var db = new GameDbContext(_dbOptions);
            GameDatabase.SeedItems(db, ItemCatalog.Gear.Select(i => new Item
            {
                Code = i.Code,
                Name = i.Name,
                Kind = i.Kind,
                Attack = i.Attack,
                Defense = i.Defense,
                MaxStack = Math.Max(1, i.MaxStack),
                SellPrice = i.SellPrice,
                Description = $"{i.Grade} · 필요 레벨 {i.RequiredLevel}",
            }));
        }

        return new GmOutcome(result.Success, result.Success ? ErrorCode.None : ErrorCode.BadRequest,
            $"reload {what}: {result.Message}", "reload", result.Message);
    }

    private GmOutcome Spawn(GameSession session, GmInvocation invocation)
    {
        var templateId = invocation.IntArg(0);
        var count = invocation.IntArg(1);
        var template = World.Template(templateId);
        if (template is null)
        {
            return new GmOutcome(false, ErrorCode.TargetNotFound, $"몬스터 ID {templateId} 를 찾을 수 없습니다", "spawn", string.Empty);
        }

        var spawned = 0;
        var total = Math.Clamp(count == int.MinValue ? 1 : count, 1, 10);
        lock (_worldGate)
        {
            for (var i = 0; i < total; i++)
            {
                World.SpawnMonster(template, session.Player!.X + _random.Next(-2, 3), session.Player.Y + _random.Next(-2, 3), session.Entity?.MapId ?? 0);
                spawned++;
            }
        }

        return new GmOutcome(true, ErrorCode.None, $"{template.Name} {spawned}마리 소환", "spawn", string.Empty);
    }

    private async Task<GmOutcome> KillAsync(GameSession session, GmInvocation invocation, CancellationToken ct)
    {
        var name = invocation.Arg(0);
        if (string.Equals(name, session.Player!.Name, StringComparison.Ordinal))
        {
            return new GmOutcome(false, ErrorCode.BadRequest, "자기 자신은 즉사시킬 수 없습니다", "kill", string.Empty);
        }

        var target = FindSessionByName(name);
        if (target?.Entity is null || target.Player is null)
        {
            return new GmOutcome(false, ErrorCode.TargetNotFound, "대상이 접속 중이 아닙니다", "kill", string.Empty);
        }

        lock (_worldGate)
        {
            World.KillPlayer(target.Entity);
        }

        MarkPlayerDead(target, session.Player.Name, ServerMetrics.NowMs());
        await SaveCharacterAsync(target, ct);
        return new GmOutcome(true, ErrorCode.None, $"{name} 즉사 처리", "kill", string.Empty);
    }

    private async Task<GmOutcome> HealAsync(GameSession session, GmInvocation invocation, CancellationToken ct)
    {
        var name = invocation.Arg(0);
        var target = name.Length == 0 ? session : FindSessionByName(name);
        if (target?.Player is null || target.Entity is null)
        {
            return new GmOutcome(false, ErrorCode.TargetNotFound, "대상이 접속 중이 아닙니다", "heal", string.Empty);
        }

        target.Entity.Hp = target.Player.MaxHp;
        target.Entity.IsDead = false;
        target.Player.Hp = target.Player.MaxHp;
        target.Player.Mp = target.Player.MaxMp;
        target.Dead = false;
        Send(target, Opcode.StatUpdate, BuildStatUpdate(target).Encode());
        await SaveCharacterAsync(target, ct);
        return new GmOutcome(true, ErrorCode.None, $"{target.Player.Name} HP/MP 회복", "heal", string.Empty);
    }
}
