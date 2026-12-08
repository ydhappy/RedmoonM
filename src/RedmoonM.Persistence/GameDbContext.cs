using Microsoft.EntityFrameworkCore;
using RedmoonM.Persistence.Entities;

namespace RedmoonM.Persistence;

/// <summary>SQLite context for the game database shared by the host and the manager.</summary>
public sealed class GameDbContext : DbContext
{
    public GameDbContext(DbContextOptions<GameDbContext> options) : base(options) { }

    public DbSet<Account> Accounts => Set<Account>();
    public DbSet<Character> Characters => Set<Character>();
    public DbSet<Item> Items => Set<Item>();
    public DbSet<InventoryEntry> Inventory => Set<InventoryEntry>();
    public DbSet<WarehouseEntry> Warehouse => Set<WarehouseEntry>();
    public DbSet<CharacterSkill> CharacterSkills => Set<CharacterSkill>();
    public DbSet<Guild> Guilds => Set<Guild>();
    public DbSet<GuildMember> GuildMembers => Set<GuildMember>();
    public DbSet<GuildVaultEntry> GuildVault => Set<GuildVaultEntry>();
    public DbSet<BlockEntry> Blocks => Set<BlockEntry>();
    public DbSet<Attendance> Attendance => Set<Attendance>();
    public DbSet<QuestProgress> QuestProgress => Set<QuestProgress>();
    public DbSet<AuditLog> AuditLogs => Set<AuditLog>();
    public DbSet<Announcement> Announcements => Set<Announcement>();
    public DbSet<Mail> Mail => Set<Mail>();
    public DbSet<Operator> Operators => Set<Operator>();
    public DbSet<EconomyIdempotency> EconomyIdempotency => Set<EconomyIdempotency>();

    protected override void OnModelCreating(ModelBuilder b)
    {
        b.Entity<Account>(e =>
        {
            e.ToTable("accounts");
            e.HasKey(x => x.Id);
            e.Property(x => x.Username).HasMaxLength(32).IsRequired();
            e.HasIndex(x => x.Username).IsUnique();
            e.Property(x => x.PasswordHash).HasMaxLength(256).IsRequired();
            e.Property(x => x.BanReason).HasMaxLength(256);
        });

        b.Entity<Character>(e =>
        {
            e.ToTable("characters");
            e.HasKey(x => x.Id);
            e.Property(x => x.Name).HasMaxLength(16).IsRequired();
            e.HasIndex(x => x.Name).IsUnique();
            e.HasIndex(x => x.AccountId);
            e.Property(x => x.Guild).HasMaxLength(24);
            e.HasOne(x => x.Account)
                .WithMany(a => a.Characters)
                .HasForeignKey(x => x.AccountId)
                .OnDelete(DeleteBehavior.Cascade);
        });

        b.Entity<Item>(e =>
        {
            e.ToTable("items");
            e.HasKey(x => x.Id);
            e.Property(x => x.Code).HasMaxLength(32).IsRequired();
            e.HasIndex(x => x.Code).IsUnique();
            e.Property(x => x.Name).HasMaxLength(48).IsRequired();
            e.Property(x => x.Description).HasMaxLength(200);
        });

        b.Entity<InventoryEntry>(e =>
        {
            e.ToTable("inventory");
            e.HasKey(x => x.Id);
            e.HasIndex(x => new { x.CharacterId, x.ItemId }).IsUnique();
            e.Property(x => x.EquipSlot).HasMaxLength(16);
            e.HasOne(x => x.Character)
                .WithMany(c => c.Inventory)
                .HasForeignKey(x => x.CharacterId)
                .OnDelete(DeleteBehavior.Cascade);
            e.HasOne(x => x.Item)
                .WithMany()
                .HasForeignKey(x => x.ItemId)
                .OnDelete(DeleteBehavior.Restrict);
        });

        b.Entity<WarehouseEntry>(e =>
        {
            e.ToTable("warehouse");
            e.HasKey(x => x.Id);
            e.HasIndex(x => new { x.CharacterId, x.ItemId }).IsUnique();
            e.HasOne(x => x.Item)
                .WithMany()
                .HasForeignKey(x => x.ItemId)
                .OnDelete(DeleteBehavior.Restrict);
        });

        b.Entity<CharacterSkill>(e =>
        {
            e.ToTable("character_skills");
            e.HasKey(x => x.Id);
            e.HasIndex(x => new { x.CharacterId, x.SkillId }).IsUnique();
            e.Property(x => x.SkillId).HasMaxLength(48).IsRequired();
        });

        b.Entity<Guild>(e =>
        {
            e.ToTable("guilds");
            e.HasKey(x => x.Id);
            e.Property(x => x.Name).HasMaxLength(24).IsRequired();
            e.HasIndex(x => x.Name).IsUnique();
            e.Property(x => x.Notice).HasMaxLength(200);
        });

        b.Entity<GuildMember>(e =>
        {
            e.ToTable("guild_members");
            e.HasKey(x => x.Id);
            e.HasIndex(x => x.CharacterId).IsUnique();
            e.HasIndex(x => x.GuildId);
        });

        b.Entity<GuildVaultEntry>(e =>
        {
            e.ToTable("guild_vault");
            e.HasKey(x => x.Id);
            e.HasIndex(x => new { x.GuildId, x.ItemId }).IsUnique();
        });

        b.Entity<BlockEntry>(e =>
        {
            e.ToTable("blocks");
            e.HasKey(x => x.Id);
            e.HasIndex(x => new { x.CharacterId, x.BlockedName }).IsUnique();
            e.Property(x => x.BlockedName).HasMaxLength(16).IsRequired();
        });

        b.Entity<Attendance>(e =>
        {
            e.ToTable("attendance");
            e.HasKey(x => x.Id);
            e.HasIndex(x => new { x.CharacterId, x.Day }).IsUnique();
            e.Property(x => x.Day).HasMaxLength(10).IsRequired();
        });

        b.Entity<QuestProgress>(e =>
        {
            e.ToTable("quest_progress");
            e.HasKey(x => x.Id);
            e.HasIndex(x => new { x.CharacterId, x.QuestId }).IsUnique();
        });

        b.Entity<AuditLog>(e =>
        {
            e.ToTable("audit_logs");
            e.HasKey(x => x.Id);
            e.Property(x => x.OperatorName).HasMaxLength(32).IsRequired();
            e.Property(x => x.OperatorRole).HasMaxLength(16).IsRequired();
            e.Property(x => x.Action).HasMaxLength(32).IsRequired();
            e.Property(x => x.TargetType).HasMaxLength(16);
            e.Property(x => x.TargetId).HasMaxLength(32);
            e.Property(x => x.TargetName).HasMaxLength(64);
            e.Property(x => x.Reason).HasMaxLength(256);
            e.Property(x => x.Detail).HasMaxLength(1024);
            e.Property(x => x.PrevHash).HasMaxLength(64);
            e.Property(x => x.Hash).HasMaxLength(64);
            e.Property(x => x.IpAddress).HasMaxLength(45);
            e.Property(x => x.Result).HasMaxLength(16);
            e.HasIndex(x => x.CreatedAtUtc);
            e.HasIndex(x => x.OperatorName);
            e.HasIndex(x => x.TargetName);
        });

        b.Entity<Announcement>(e =>
        {
            e.ToTable("announcements");
            e.HasKey(x => x.Id);
            e.Property(x => x.Text).HasMaxLength(500).IsRequired();
            e.Property(x => x.CreatedBy).HasMaxLength(32);
        });

        b.Entity<Mail>(e =>
        {
            e.ToTable("mail");
            e.HasKey(x => x.Id);
            e.HasIndex(x => x.CharacterId);
            e.Property(x => x.Subject).HasMaxLength(100).IsRequired();
            e.Property(x => x.Body).HasMaxLength(1000);
            e.Property(x => x.SentBy).HasMaxLength(32);
            e.HasOne(x => x.Character)
                .WithMany()
                .HasForeignKey(x => x.CharacterId)
                .OnDelete(DeleteBehavior.Cascade);
        });

        b.Entity<EconomyIdempotency>(e =>
        {
            e.ToTable("economy_idempotency");
            e.HasKey(x => x.Id);
            e.HasIndex(x => new { x.CharacterId, x.RequestKey }).IsUnique();
            e.HasIndex(x => x.CreatedAtUtc);
            e.Property(x => x.RequestKey).HasMaxLength(64).IsRequired();
            e.Property(x => x.Kind).HasMaxLength(16).IsRequired();
            e.Property(x => x.Direction).HasMaxLength(16).IsRequired().HasDefaultValue(string.Empty);
            e.Property(x => x.GoldDelta).HasDefaultValue(0L);
            e.Property(x => x.ResultJson).HasMaxLength(512);
            e.Property(x => x.ResultHash).HasMaxLength(64);
        });

        b.Entity<Operator>(e =>
        {
            e.ToTable("operators");
            e.HasKey(x => x.Id);
            e.Property(x => x.Name).HasMaxLength(32).IsRequired();
            e.HasIndex(x => x.Name).IsUnique();
            e.Property(x => x.PasswordHash).HasMaxLength(256).IsRequired();
            e.Property(x => x.Role).HasMaxLength(16).IsRequired();
            e.Property(x => x.LastLoginIp).HasMaxLength(45);
        });
    }
}
