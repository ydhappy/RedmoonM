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

/// <summary>inventory — how many of an item a character owns.</summary>
public sealed class InventoryEntry
{
    public long Id { get; set; }
    public long CharacterId { get; set; }
    public Character? Character { get; set; }
    public long ItemId { get; set; }
    public Item? Item { get; set; }
    public int Quantity { get; set; }
    public DateTime AcquiredAtUtc { get; set; }
}

/// <summary>audit_logs — every operator action that changes a player's data.</summary>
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
}
