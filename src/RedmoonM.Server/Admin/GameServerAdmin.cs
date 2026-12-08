using Microsoft.EntityFrameworkCore;
using RedmoonM.Persistence;
using RedmoonM.Persistence.Entities;
using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using RedmoonM.Server.Catalogs;
using RedmoonM.Server.Gm;
using RedmoonM.Server.World;

namespace RedmoonM.Server.Admin;

/// <summary>One online player as the manager console shows it.</summary>
public sealed record OnlinePlayer(
    long AccountId,
    long CharacterId,
    int EntityId,
    string Name,
    int Level,
    byte Class,
    string ClassName,
    int X,
    int Y,
    int Hp,
    int MaxHp,
    int Channel,
    string Guild,
    int PartySize,
    long Gold,
    int Honor,
    string RemoteAddress,
    long ConnectedSeconds,
    bool Dead);

/// <summary>One monster template with its live count (manager spawn management).</summary>
public sealed record SpawnSummary(int TemplateId, string Name, int Level, int MaxHp, int Attack, int Defense,
    bool IsBoss, int SpawnCount, double RespawnSeconds, int AliveNow, string DropItemCode, double DropChance);

/// <summary>
/// Headless operator operations used by the manager console and the host's internal API.
/// Everything that changes player data writes an audit row with the operator's IP, so the manager
/// and the in-game // commands leave the same trail in audit_logs.
/// </summary>
public sealed class GameServerAdmin
{
    private readonly GameCore _core;
    private readonly DbContextOptions<GameDbContext> _dbOptions;

    public GameServerAdmin(GameCore core, DbContextOptions<GameDbContext> dbOptions)
    {
        _core = core;
        _dbOptions = dbOptions;
    }

    public IReadOnlyList<OnlinePlayer> Players() =>
        _core.Sessions
            .Where(s => s.InWorld && s.Player is not null && s.Entity is not null)
            .OrderBy(s => s.Player!.Name)
            .Select(s => new OnlinePlayer(
                s.AccountId,
                s.Player!.CharacterId,
                s.Entity!.Id,
                s.Player.Name,
                s.Player.Level,
                s.Player.Class,
                ClassCatalog.ById(s.Player.Class).Name,
                s.Entity.X,
                s.Entity.Y,
                s.Entity.Hp,
                s.Player.MaxHp,
                s.Player.Channel,
                s.GuildName,
                s.Party?.Members.Count ?? 0,
                s.Player.Gold,
                s.Player.Honor,
                GameCore.RemoteIp(s),
                (long)(DateTimeOffset.UtcNow - s.ConnectedAt).TotalSeconds,
                s.Dead))
            .ToList();

    public IReadOnlyList<SpawnSummary> Spawns(IEnumerable<MonsterTemplate> templates)
    {
        var alive = _core.World.Entities
            .Where(e => e.Kind == EntityKind.Monster && e.IsAlive)
            .GroupBy(e => e.TemplateId)
            .ToDictionary(g => g.Key, g => g.Count());

        return templates.Select(t => new SpawnSummary(t.TemplateId, t.Name, t.Level, t.MaxHp, t.Attack, t.Defense,
            t.IsBoss, t.SpawnCount, t.RespawnSeconds, alive.GetValueOrDefault(t.TemplateId), t.DropItemCode, t.DropChance)).ToList();
    }

    /// <summary>Moves an online character. Returns false when the character is not in the world.</summary>
    public async Task<(bool Ok, string Message)> TeleportAsync(string characterName, int x, int y, string actor, string ip, CancellationToken ct = default)
    {
        var target = _core.FindSessionByName(characterName);
        if (target?.Entity is null || target.Player is null)
        {
            return (false, "접속 중인 캐릭터가 아닙니다");
        }

        lock (typeof(GameServerAdmin))
        {
            _core.World.Teleport(target.Entity, x, y);
        }

        target.Player.X = target.Entity.X;
        target.Player.Y = target.Entity.Y;
        target.PendingEvents.Add("운영자에 의해 이동되었습니다");
        _core.Send(target, Opcode.StatUpdate, _core.BuildStatUpdatePublic(target).Encode());
        await _core.SaveCharacterPublicAsync(target, ct);
        await AuditAsync(actor, "teleport", target.Player.CharacterId, target.Player.Name, "운영자 이동",
            $"{x},{y}", ip, ct);
        return (true, $"{characterName} → {target.Entity.X},{target.Entity.Y}");
    }

    public async Task<(bool Ok, string Message)> WhisperAsync(string characterName, string text, string actor, string ip, CancellationToken ct = default)
    {
        var target = _core.FindSessionByName(characterName);
        if (target?.Player is null)
        {
            return (false, "접속 중인 캐릭터가 아닙니다");
        }

        var message = text.Length > 200 ? text[..200] : text;
        _core.Send(target, Opcode.ChatDelivered, new ChatDelivered(ChatScopes.Whisper, actor, target.Player.Name,
            message, ServerMetrics.NowMs()).Encode());
        target.PendingEvents.Add($"[귓속말] {actor}: {message}");
        await AuditAsync(actor, "whisper", target.Player.CharacterId, target.Player.Name, "-", message, ip, ct);
        return (true, $"{characterName} 에게 귓속말 전송");
    }

    public async Task<(bool Ok, string Message)> KickAsync(string characterName, string reason, string actor, string ip, CancellationToken ct = default)
    {
        var target = _core.FindSessionByName(characterName);
        if (target?.Player is null)
        {
            return (false, "접속 중인 캐릭터가 아닙니다");
        }

        _core.Disconnect(target, reason);
        await AuditAsync(actor, "kick", target.Player.CharacterId, target.Player.Name, reason, "세션 종료", ip, ct);
        return (true, $"{characterName} 접속 종료");
    }

    public async Task<(bool Ok, string Message)> SummonToTownAsync(string characterName, string actor, string ip, CancellationToken ct = default)
    {
        var target = _core.FindSessionByName(characterName);
        if (target?.Entity is null)
        {
            return (false, "접속 중인 캐릭터가 아닙니다");
        }

        var map = _core.World.Map;
        var x = map.Width / 2;
        var y = map.Height / 2;
        var result = await TeleportAsync(characterName, x, y, actor, ip, ct);
        if (target.Player is not null)
        {
            target.PendingEvents.Add("운영자에 의해 마을로 소환되었습니다");
        }

        await AuditAsync(actor, "summon", target.Player?.CharacterId ?? 0, characterName, "운영자 소환", $"{x},{y}", ip, ct);
        return result;
    }

    public async Task<(bool Ok, string Message)> SpawnAsync(int templateId, int count, string actor, string ip,
        IEnumerable<MonsterTemplate> templates, CancellationToken ct = default)
    {
        var template = templates.FirstOrDefault(t => t.TemplateId == templateId);
        if (template is null)
        {
            return (false, $"몬스터 ID {templateId} 를 찾을 수 없습니다");
        }

        var total = Math.Clamp(count <= 0 ? 1 : count, 1, 10);
        var map = _core.World.Map;
        var centreX = map.Width / 2;
        var centreY = map.Height / 2;
        for (var i = 0; i < total; i++)
        {
            _core.World.SpawnMonster(template, centreX + i * 2, centreY + i * 2, map.Id);
        }

        await AuditAsync(actor, "spawn", templateId, template.Name, "운영자 소환", $"{total}마리", ip, ct);
        return (true, $"{template.Name} {total}마리 소환");
    }

    public async Task<(bool Ok, string Message)> ReloadAsync(string what, string actor, string ip, CancellationToken ct = default)
    {
        var result = what switch
        {
            "items" => _core.Reloader.ReloadItems(),
            "skills" => _core.Reloader.ReloadSkills(),
            "seed" => _core.Reloader.ReloadAll(),
            "drops" => _core.Reloader.ValidateDrops(MonsterTemplate.Default),
            _ => new ReloadResult(false, "items|skills|seed|drops 중 하나를 지정하세요", 0),
        };

        await AuditAsync(actor, "reload", 0, what, "카탈로그 재적재", result.Message, ip, ct);
        return (result.Success, result.Message);
    }

    public async Task<(bool Ok, string Message)> SetPhaseAsync(ServerPhase phase, string actor, string ip, CancellationToken ct = default)
    {
        await _core.SetPhaseAsync(phase, actor, ct);
        await AuditAsync(actor, "phase_change", 0, "server", "-", phase.ToString(), ip, ct);
        return (true, $"서버 상태 → {phase}");
    }

    private async Task AuditAsync(string actor, string action, long characterId, string characterName,
        string reason, string detail, string ip, CancellationToken ct)
    {
        await using var db = new GameDbContext(_dbOptions);
        AuditChain.Append(db, actor, "ADMIN", action, "character", characterId.ToString(), characterName,
            reason, detail, ip, "ok");
        await db.SaveChangesAsync(ct);
    }

    /// <summary>Character detail for the manager screen: stats, gear, skills, quests.</summary>
    public async Task<CharacterAdminDetail?> CharacterDetailAsync(long characterId, CancellationToken ct = default)
    {
        await using var db = new GameDbContext(_dbOptions);
        var character = await db.Characters.FirstOrDefaultAsync(c => c.Id == characterId, ct);
        if (character is null)
        {
            return null;
        }

        var inventory = await db.Inventory
            .Where(i => i.CharacterId == characterId)
            .Join(db.Items, i => i.ItemId, item => item.Id, (i, item) => new { i, item })
            .Select(x => new InventoryRow(x.i.Id, x.item.Code, x.item.Name, x.i.Quantity, x.i.EnhanceLevel, x.i.EquipSlot))
            .ToListAsync(ct);

        var skills = await db.CharacterSkills
            .Where(s => s.CharacterId == characterId)
            .Select(s => new SkillRow(s.SkillId, s.SkillLevel, s.LearnedAtUtc))
            .ToListAsync(ct);

        var quests = await db.QuestProgress
            .Where(q => q.CharacterId == characterId)
            .Select(q => new QuestRow(q.QuestId, q.Progress, q.State))
            .ToListAsync(ct);

        var mail = await db.Mail.CountAsync(m => m.CharacterId == characterId && !m.IsClaimed, ct);
        var guild = await db.GuildMembers.FirstOrDefaultAsync(m => m.CharacterId == characterId, ct);
        var online = _core.Sessions.FirstOrDefault(s => s.Player?.CharacterId == characterId);
        var audits = await db.AuditLogs
            .Where(a => a.TargetName == character.Name || a.TargetId == characterId.ToString())
            .OrderByDescending(a => a.Id)
            .Take(10)
            .Select(a => new AuditRow(a.Id, a.OperatorName, a.Action, a.Result, a.Reason, a.CreatedAtUtc, a.IpAddress))
            .ToListAsync(ct);

        return new CharacterAdminDetail(character.Id, character.Name, character.Class,
            ClassCatalog.ById(character.Class).Name, character.Level, character.Exp, character.Gold, character.Honor,
            character.Str, character.Spr, character.Dex, character.Pow, character.StatPoints,
            character.Hp, character.MaxHp, character.Mp, character.MaxMp, character.X, character.Y, character.Channel,
            character.Guild, character.PvpKills, character.PvpDeaths, character.DeletedAtUtc,
            online is not null, inventory, skills, quests, mail, guild?.Rank ?? 0, audits);
    }

    public sealed record InventoryRow(long EntryId, string Code, string Name, int Quantity, int EnhanceLevel, string EquipSlot);
    public sealed record SkillRow(string SkillId, int Level, DateTime LearnedAtUtc);
    public sealed record QuestRow(int QuestId, int Progress, byte State);
    public sealed record AuditRow(long Id, string Operator, string Action, string Result, string Reason, DateTime CreatedAtUtc, string IpAddress);

    public sealed record CharacterAdminDetail(
        long Id, string Name, byte Class, string ClassName, int Level, int Exp, long Gold, int Honor,
        int Str, int Spr, int Dex, int Pow, int StatPoints,
        int Hp, int MaxHp, int Mp, int MaxMp, int X, int Y, int Channel, string Guild,
        int PvpKills, int PvpDeaths, DateTime? DeletedAtUtc, bool Online,
        IReadOnlyList<InventoryRow> Inventory, IReadOnlyList<SkillRow> Skills, IReadOnlyList<QuestRow> Quests,
        int UnclaimedMail, byte GuildRank, IReadOnlyList<AuditRow> RecentAudit);
}
