namespace RedmoonM.Persistence.Entities;

/// <summary>accounts — a player login.</summary>
public sealed class Account
{
    public long Id { get; set; }
    public string Username { get; set; } = string.Empty;
    public string PasswordHash { get; set; } = string.Empty;
    public DateTime CreatedAtUtc { get; set; }
    public DateTime? LastLoginAtUtc { get; set; }
    public bool IsBanned { get; set; }
    public string BanReason { get; set; } = string.Empty;

    /// <summary>Null = permanent ban; otherwise the ban lifts at this time (temporary //ban).</summary>
    public DateTime? BanUntilUtc { get; set; }

    /// <summary>0 = normal player, 1 = GM (in-game commands), 2 = admin (same as GM in game).</summary>
    public int GmLevel { get; set; }

    public List<Character> Characters { get; set; } = new();
}

/// <summary>characters — a playable character owned by an account.</summary>
public sealed class Character
{
    public long Id { get; set; }
    public long AccountId { get; set; }
    public Account? Account { get; set; }

    public string Name { get; set; } = string.Empty;
    public byte Class { get; set; }
    public int Level { get; set; } = 1;
    public int Exp { get; set; }
    public int Hp { get; set; } = 100;
    public int MaxHp { get; set; } = 100;
    public int Mp { get; set; } = 50;
    public int MaxMp { get; set; } = 50;

    /// <summary>Virtual currency. Only the manager grants it, and every grant is audited.</summary>
    public long Gold { get; set; }

    public int MapId { get; set; } = 1;
    public int Channel { get; set; }
    public int X { get; set; } = 32;
    public int Y { get; set; } = 32;
    public string Guild { get; set; } = string.Empty;
    public DateTime CreatedAtUtc { get; set; }
    public DateTime? LastSeenUtc { get; set; }

    // ---------------------------------------------------------------- 0.2.0
    /// <summary>Primary stats start at 10 (seed design base_at_level_1).</summary>
    public int Str { get; set; } = 10;
    public int Spr { get; set; } = 10;
    public int Dex { get; set; } = 10;
    public int Pow { get; set; } = 10;

    /// <summary>Unspent points. +3 per level (seed design bonus_points_per_level).</summary>
    public int StatPoints { get; set; }

    /// <summary>Honor/명성: positive = good, negative = evil, 0 = neutral.</summary>
    public int Honor { get; set; }

    public int PvpKills { get; set; }
    public int PvpDeaths { get; set; }

    /// <summary>Set when the player asked for deletion; the row is purged after the grace period.</summary>
    public DateTime? DeletedAtUtc { get; set; }

    public List<InventoryEntry> Inventory { get; set; } = new();
}

/// <summary>items — the item catalog (definitions, not owned stacks).</summary>
public sealed class Item
{
    public long Id { get; set; }
    public string Code { get; set; } = string.Empty;
    public string Name { get; set; } = string.Empty;

    /// <summary>0 = material, 1 = weapon, 2 = armor, 3 = consume, 4 = quest.</summary>
    public byte Kind { get; set; }

    public int Attack { get; set; }
    public int Defense { get; set; }
    public int MaxStack { get; set; } = 99;
    public int SellPrice { get; set; }
    public string Description { get; set; } = string.Empty;
}

/// <summary>inventory — how many of an item a character owns, plus its wear/enhancement state.</summary>
public sealed class InventoryEntry
{
    public long Id { get; set; }
    public long CharacterId { get; set; }
    public Character? Character { get; set; }
    public long ItemId { get; set; }
    public Item? Item { get; set; }
    public int Quantity { get; set; }
    public DateTime AcquiredAtUtc { get; set; }

    /// <summary>+0 .. +20 (seed enhancement.max_level).</summary>
    public int EnhanceLevel { get; set; }

    /// <summary>Worn slot (see Protocol EquipSlots); empty when the stack sits in the bag.</summary>
    public string EquipSlot { get; set; } = string.Empty;
}

/// <summary>warehouse — the character's storage chest.</summary>
public sealed class WarehouseEntry
{
    public long Id { get; set; }
    public long CharacterId { get; set; }
    public Character? Character { get; set; }
    public long ItemId { get; set; }
    public Item? Item { get; set; }
    public int Quantity { get; set; }
    public int EnhanceLevel { get; set; }
    public DateTime StoredAtUtc { get; set; }
}

/// <summary>character_skills — learned skills.</summary>
public sealed class CharacterSkill
{
    public long Id { get; set; }
    public long CharacterId { get; set; }
    public Character? Character { get; set; }
    public string SkillId { get; set; } = string.Empty;
    public int SkillLevel { get; set; } = 1;
    public DateTime LearnedAtUtc { get; set; }
}

/// <summary>guilds — one player guild.</summary>
public sealed class Guild
{
    public long Id { get; set; }
    public string Name { get; set; } = string.Empty;
    public long MasterCharacterId { get; set; }
    public int Level { get; set; } = 1;
    public long VaultGold { get; set; }
    public int Mark { get; set; }
    public string Notice { get; set; } = string.Empty;
    public DateTime CreatedAtUtc { get; set; }
}

/// <summary>guild_members — membership and rank.</summary>
public sealed class GuildMember
{
    public long Id { get; set; }
    public long GuildId { get; set; }
    public long CharacterId { get; set; }
    /// <summary>0 = 일반, 1 = 부길드장, 2 = 길드장.</summary>
    public byte Rank { get; set; }
    public DateTime JoinedAtUtc { get; set; }
}

/// <summary>guild_vault — item stacks held by a guild.</summary>
public sealed class GuildVaultEntry
{
    public long Id { get; set; }
    public long GuildId { get; set; }
    public long ItemId { get; set; }
    public int Quantity { get; set; }
    public int EnhanceLevel { get; set; }
    public DateTime StoredAtUtc { get; set; }
}

/// <summary>blocks — chat block list, stored by name so it works while the target is offline.</summary>
public sealed class BlockEntry
{
    public long Id { get; set; }
    public long CharacterId { get; set; }
    public string BlockedName { get; set; } = string.Empty;
    public DateTime CreatedAtUtc { get; set; }
}

/// <summary>attendance — one row per claimed day.</summary>
public sealed class Attendance
{
    public long Id { get; set; }
    public long CharacterId { get; set; }
    /// <summary>yyyy-MM-dd in the server's local day.</summary>
    public string Day { get; set; } = string.Empty;
    public int Streak { get; set; }
    public long Gold { get; set; }
    public DateTime ClaimedAtUtc { get; set; }
}

/// <summary>quest_progress — one row per accepted quest.</summary>
public sealed class QuestProgress
{
    public long Id { get; set; }
    public long CharacterId { get; set; }
    public int QuestId { get; set; }
    public int Progress { get; set; }
    /// <summary>1 = active, 2 = complete (reward pending/paid).</summary>
    public byte State { get; set; }
    public DateTime UpdatedAtUtc { get; set; }
}

/// <summary>audit_logs — every operator action that changes a player's data (append-only hash chain).</summary>
public sealed class AuditLog
{
    public long Id { get; set; }
    public string OperatorName { get; set; } = string.Empty;
    public string OperatorRole { get; set; } = string.Empty;
    public string Action { get; set; } = string.Empty;
    public string TargetType { get; set; } = string.Empty;
    public string TargetId { get; set; } = string.Empty;
    public string TargetName { get; set; } = string.Empty;
    public string Reason { get; set; } = string.Empty;
    public string Detail { get; set; } = string.Empty;
    public DateTime CreatedAtUtc { get; set; }

    /// <summary>Hash of the previous row (empty for the first row).</summary>
    public string PrevHash { get; set; } = string.Empty;

    /// <summary>SHA-256 over the previous hash and this row's fields.</summary>
    public string Hash { get; set; } = string.Empty;

    /// <summary>Client address the command came from (manager HTTP or game socket).</summary>
    public string IpAddress { get; set; } = string.Empty;

    /// <summary>ok / denied / failed — the outcome of the audited action.</summary>
    public string Result { get; set; } = "ok";
}

/// <summary>announcements — broadcast notices sent from the manager.</summary>
public sealed class Announcement
{
    public long Id { get; set; }
    public string Text { get; set; } = string.Empty;
    public string CreatedBy { get; set; } = string.Empty;
    public DateTime CreatedAtUtc { get; set; }
}

/// <summary>mail — in-game mail with optional attachment.</summary>
public sealed class Mail
{
    public long Id { get; set; }
    public long CharacterId { get; set; }
    public Character? Character { get; set; }
    public string Subject { get; set; } = string.Empty;
    public string Body { get; set; } = string.Empty;
    public long? ItemId { get; set; }
    public int ItemQuantity { get; set; }
    public long Gold { get; set; }
    public string SentBy { get; set; } = string.Empty;
    public DateTime CreatedAtUtc { get; set; }
    public bool IsRead { get; set; }
    public bool IsClaimed { get; set; }

    /// <summary>After this the attachment can no longer be claimed (30 days by default).</summary>
    public DateTime? ExpiresAtUtc { get; set; }
}

/// <summary>operators — manager console users (admin / GM).</summary>
public sealed class Operator
{
    public long Id { get; set; }
    public string Name { get; set; } = string.Empty;
    public string PasswordHash { get; set; } = string.Empty;
    public string Role { get; set; } = "GM";
    public DateTime CreatedAtUtc { get; set; }
    public DateTime? LastLoginAtUtc { get; set; }
    public string LastLoginIp { get; set; } = string.Empty;
}

/// <summary>
/// economy_idempotency — 경제 명령(구매·판매·보상·드롭)의 멱등성 키. 표준 SV-09.
/// (CharacterId, RequestKey) 가 유일하며, 같은 키가 다시 오면 저장된 결과를 그대로 돌려준다.
/// 24시간이 지난 행은 기동 시 정리한다.
/// </summary>
public sealed class EconomyIdempotency
{
    public long Id { get; set; }
    public long CharacterId { get; set; }
    public string RequestKey { get; set; } = string.Empty;

    /// <summary>shop_buy / shop_sell / kill_reward 같은 명령 종류.</summary>
    public string Kind { get; set; } = string.Empty;

    /// <summary>
    /// 재화 흐름 구분(2026-12-09): <c>debit</c>(지급 — 구매로 나감) · <c>credit</c>(차감 — 판매로 들어옴) ·
    /// <c>reward</c>(보상). 집계 쿼리(<see cref="RedmoonM.Server.Economy.EconomyLedger.SummaryAsync"/>)의 축이다.
    /// </summary>
    public string Direction { get; set; } = string.Empty;

    /// <summary>이 명령으로 움직인 골드(부호 포함, 보상은 +). 집계 쿼리가 합산한다.</summary>
    public long GoldDelta { get; set; }

    /// <summary>처리 결과 JSON(재요청 시 그대로 반환).</summary>
    public string ResultJson { get; set; } = string.Empty;

    /// <summary>결과 요약 해시(감사·대조용).</summary>
    public string ResultHash { get; set; } = string.Empty;
    public DateTime CreatedAtUtc { get; set; }
}
