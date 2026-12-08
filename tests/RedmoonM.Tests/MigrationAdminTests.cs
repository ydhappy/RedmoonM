using Microsoft.Data.Sqlite;
using Microsoft.EntityFrameworkCore;
using RedmoonM.Manager;
using RedmoonM.Persistence;
using RedmoonM.Persistence.Entities;
using RedmoonM.Server;
using RedmoonM.Server.Admin;
using RedmoonM.Server.World;
using Xunit;

namespace RedmoonM.Tests;

/// <summary>
/// The schema must upgrade an existing 0.1.0 database in place: additive tables and columns only,
/// nothing dropped or rewritten, and old audit rows still readable.
/// </summary>
public class MigrationTests
{
    private static string CreateLegacyDatabase()
    {
        var path = Path.Combine(Path.GetTempPath(), $"redmoon-legacy-{Guid.NewGuid():N}.db");
        var connectionString = new SqliteConnectionStringBuilder { DataSource = path }.ToString();
        using var connection = new SqliteConnection(connectionString);
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = """
            CREATE TABLE "accounts" (
                "Id" INTEGER NOT NULL CONSTRAINT "PK_accounts" PRIMARY KEY AUTOINCREMENT,
                "Username" TEXT NOT NULL,
                "PasswordHash" TEXT NOT NULL,
                "CreatedAtUtc" TEXT NOT NULL,
                "LastLoginAtUtc" TEXT NULL,
                "IsBanned" INTEGER NOT NULL,
                "BanReason" TEXT NOT NULL
            );
            CREATE UNIQUE INDEX "IX_accounts_Username" ON "accounts" ("Username");
            CREATE TABLE "characters" (
                "Id" INTEGER NOT NULL CONSTRAINT "PK_characters" PRIMARY KEY AUTOINCREMENT,
                "AccountId" INTEGER NOT NULL,
                "Name" TEXT NOT NULL,
                "Class" INTEGER NOT NULL,
                "Level" INTEGER NOT NULL,
                "Exp" INTEGER NOT NULL,
                "Hp" INTEGER NOT NULL,
                "MaxHp" INTEGER NOT NULL,
                "Mp" INTEGER NOT NULL,
                "MaxMp" INTEGER NOT NULL,
                "Gold" INTEGER NOT NULL,
                "MapId" INTEGER NOT NULL,
                "Channel" INTEGER NOT NULL,
                "X" INTEGER NOT NULL,
                "Y" INTEGER NOT NULL,
                "Guild" TEXT NOT NULL,
                "CreatedAtUtc" TEXT NOT NULL,
                "LastSeenUtc" TEXT NULL
            );
            CREATE TABLE "items" (
                "Id" INTEGER NOT NULL CONSTRAINT "PK_items" PRIMARY KEY AUTOINCREMENT,
                "Code" TEXT NOT NULL,
                "Name" TEXT NOT NULL,
                "Kind" INTEGER NOT NULL,
                "Attack" INTEGER NOT NULL,
                "Defense" INTEGER NOT NULL,
                "MaxStack" INTEGER NOT NULL,
                "SellPrice" INTEGER NOT NULL,
                "Description" TEXT NOT NULL
            );
            CREATE TABLE "inventory" (
                "Id" INTEGER NOT NULL CONSTRAINT "PK_inventory" PRIMARY KEY AUTOINCREMENT,
                "CharacterId" INTEGER NOT NULL,
                "ItemId" INTEGER NOT NULL,
                "Quantity" INTEGER NOT NULL,
                "AcquiredAtUtc" TEXT NOT NULL
            );
            CREATE TABLE "audit_logs" (
                "Id" INTEGER NOT NULL CONSTRAINT "PK_audit_logs" PRIMARY KEY AUTOINCREMENT,
                "OperatorName" TEXT NOT NULL,
                "OperatorRole" TEXT NOT NULL,
                "Action" TEXT NOT NULL,
                "TargetType" TEXT NOT NULL,
                "TargetId" TEXT NOT NULL,
                "TargetName" TEXT NOT NULL,
                "Reason" TEXT NOT NULL,
                "Detail" TEXT NOT NULL,
                "CreatedAtUtc" TEXT NOT NULL
            );
            CREATE TABLE "mail" (
                "Id" INTEGER NOT NULL CONSTRAINT "PK_mail" PRIMARY KEY AUTOINCREMENT,
                "CharacterId" INTEGER NOT NULL,
                "Subject" TEXT NOT NULL,
                "Body" TEXT NOT NULL,
                "ItemId" INTEGER NULL,
                "ItemQuantity" INTEGER NOT NULL,
                "Gold" INTEGER NOT NULL,
                "SentBy" TEXT NOT NULL,
                "CreatedAtUtc" TEXT NOT NULL,
                "IsRead" INTEGER NOT NULL,
                "IsClaimed" INTEGER NOT NULL
            );
            INSERT INTO "accounts" ("Username","PasswordHash","CreatedAtUtc","IsBanned","BanReason")
                VALUES ('legacy','hash','2026-12-01T00:00:00',0,'');
            INSERT INTO "characters" ("AccountId","Name","Class","Level","Exp","Hp","MaxHp","Mp","MaxMp","Gold","MapId","Channel","X","Y","Guild","CreatedAtUtc")
                VALUES (1,'옛캐릭',0,7,123,50,120,10,60,9999,1,0,77,88,'','2026-12-01T00:00:00');
            INSERT INTO "audit_logs" ("OperatorName","OperatorRole","Action","TargetType","TargetId","TargetName","Reason","Detail","CreatedAtUtc")
                VALUES ('admin','admin','grant','character','1','옛캐릭','레거시','골드 +10','2026-12-01T01:00:00');
            """;
        command.ExecuteNonQuery();
        return path;
    }

    [Fact]
    public void LegacyDatabase_IsUpgradedWithoutLosingRows()
    {
        var path = CreateLegacyDatabase();
        try
        {
            var options = GameDatabase.BuildOptions(path);
            var changes = GameDatabase.Initialize(options);

            Assert.Contains("characters.Str", changes);
            Assert.Contains("characters.DeletedAtUtc", changes);
            Assert.Contains("inventory.EnhanceLevel", changes);
            Assert.Contains("mail.ExpiresAtUtc", changes);
            Assert.Contains("audit_logs.Hash", changes);
            Assert.Contains("accounts.BanUntilUtc", changes);

            using var db = new GameDbContext(options);
            Assert.True(SchemaMigrator.HasColumn(db, "characters", "Str"));
            Assert.True(SchemaMigrator.HasColumn(db, "characters", "StatPoints"));
            Assert.True(SchemaMigrator.HasColumn(db, "inventory", "EquipSlot"));
            Assert.True(SchemaMigrator.HasColumn(db, "operators", "LastLoginIp"));

            var character = db.Characters.Single();
            Assert.Equal("옛캐릭", character.Name);
            Assert.Equal(77, character.X);
            Assert.Equal(88, character.Y);
            Assert.Equal(10, character.Str);       // default applied
            Assert.Null(character.DeletedAtUtc);

            var account = db.Accounts.Single();
            Assert.Equal("legacy", account.Username);
            Assert.Equal(0, account.GmLevel);

            // New tables exist for the new features.
            Assert.Empty(db.Guilds.ToList());
            Assert.Empty(db.Attendance.ToList());
            Assert.Empty(db.QuestProgress.ToList());
            Assert.Empty(db.Warehouse.ToList());
        }
        finally
        {
            SqliteConnection.ClearAllPools();
            File.Delete(path);
        }
    }

    [Fact]
    public void SecondRun_AppliesNoFurtherChanges()
    {
        var path = CreateLegacyDatabase();
        try
        {
            var options = GameDatabase.BuildOptions(path);
            var first = GameDatabase.Initialize(options);
            Assert.NotEmpty(first);

            var second = GameDatabase.Initialize(options);
            Assert.Empty(second);
        }
        finally
        {
            SqliteConnection.ClearAllPools();
            File.Delete(path);
        }
    }

    [Fact]
    public void LegacyAuditRows_AreTreatedAsTheChainPrefix()
    {
        var path = CreateLegacyDatabase();
        try
        {
            var options = GameDatabase.BuildOptions(path);
            GameDatabase.Initialize(options);

            using (var db = new GameDbContext(options))
            {
                var verification = AuditChain.Verify(db);
                Assert.True(verification.Ok);
                Assert.Equal(1, verification.LegacyRows);
                Assert.Equal(0, verification.CheckedRows);
            }

            using (var db = new GameDbContext(options))
            {
                AuditChain.Append(db, "admin", "ADMIN", "grant", "character", "1", "옛캐릭", "새 규칙", "골드 +1");
                db.SaveChanges();
            }

            using (var db = new GameDbContext(options))
            {
                var verification = AuditChain.Verify(db);
                Assert.True(verification.Ok);
                Assert.Equal(1, verification.CheckedRows);
                Assert.Equal(1, verification.LegacyRows);
            }
        }
        finally
        {
            SqliteConnection.ClearAllPools();
            File.Delete(path);
        }
    }

    [Fact]
    public void SeedItems_RunsOnceAndDeduplicatesCodes()
    {
        using var fixture = new GameFixture();
        using var db = new GameDbContext(fixture.DbOptions);

        var added = GameDatabase.SeedItems(db, new[]
        {
            new Item { Code = "dup_test", Name = "중복", Kind = 0 },
            new Item { Code = "dup_test", Name = "중복2", Kind = 0 },
            GameDatabase.DefaultItems().First(),
        });

        Assert.Equal(1, added);
        Assert.Single(db.Items.Where(i => i.Code == "dup_test"));
        Assert.Equal(0, GameDatabase.SeedItems(db, GameDatabase.DefaultItems()));
    }

    [Fact]
    public async Task ManagerBan_WithMinutes_SetsAnExpiryWindow()
    {
        using var fixture = new GameFixture();
        await Flow.LoginAsync(fixture.Core, new FakeTransport(), "mgrban");
        var operations = new ManagerOperations(fixture.DbOptions, new ManagerPaths(fixture.DatabasePath, Path.GetTempPath()));
        var admin = new AdminPrincipal("admin", "admin", "t", DateTimeOffset.UtcNow.AddHours(1));

        await using (var db = fixture.NewDbContext())
        {
            var account = db.Accounts.Single(a => a.Username == "mgrban");
            var result = await operations.BanAsync(admin, account.Id, "테스트 정지", minutes: 15);
            Assert.True(result.Ok, result.Message);
        }

        await using var check = fixture.NewDbContext();
        var banned = check.Accounts.Single(a => a.Username == "mgrban");
        Assert.True(banned.IsBanned);
        Assert.NotNull(banned.BanUntilUtc);
        Assert.True(banned.BanUntilUtc > DateTime.UtcNow);
        Assert.Contains(check.AuditLogs, a => a.Action == "ban" && a.Detail.Contains("15분"));
    }

    [Fact]
    public async Task ManagerGrant_WritesIntoTheSameHashChain()
    {
        using var fixture = new GameFixture();
        var session = await Flow.LoginAsync(fixture.Core, new FakeTransport(), "mgrgrant");
        await Flow.CreateCharacterAsync(fixture.Core, session, "지급대상");
        var operations = new ManagerOperations(fixture.DbOptions, new ManagerPaths(fixture.DatabasePath, Path.GetTempPath()));
        var admin = new AdminPrincipal("admin", "admin", "t", DateTimeOffset.UtcNow.AddHours(1));

        var result = await operations.GrantAsync(admin, "지급대상", "ash_dust", 2, 100, "검증 지급");
        Assert.True(result.Ok, result.Message);

        // A GM command afterwards must continue the same chain.
        var gm = await Flow.JoinAsOperatorAsync(fixture.Core, new FakeTransport(), "mgrgrant2", "운영체인");
        await fixture.Core.ExecuteGmCommandAsync(gm,
            new RedmoonM.Protocol.Messages.GmCommandRequest("//gold 운영체인 10 체인 검증"));

        await using var db = fixture.NewDbContext();
        var verification = AuditChain.Verify(db);
        Assert.True(verification.Ok);
        Assert.True(verification.CheckedRows >= 2);
    }

    [Fact]
    public async Task AdminPlayers_ExposeOnlineStateForTheManagerScreen()
    {
        using var fixture = new GameFixture();
        var session = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "adminview", "화면대상");
        var admin = new GameServerAdmin(fixture.Core, fixture.DbOptions);

        var players = admin.Players();

        var row = Assert.Single(players);
        Assert.Equal("화면대상", row.Name);
        Assert.Equal(1, row.Level);
        Assert.True(row.MaxHp > 0);
        Assert.False(string.IsNullOrEmpty(row.RemoteAddress));
    }

    [Fact]
    public async Task AdminTeleportAndWhisper_ReachThePlayerAndAreAudited()
    {
        using var fixture = new GameFixture();
        var transport = new FakeTransport();
        var session = await Flow.JoinAsync(fixture.Core, transport, "adminops", "대상화면");
        var admin = new GameServerAdmin(fixture.Core, fixture.DbOptions);

        var moved = await admin.TeleportAsync("대상화면", 33, 44, "admin", "10.0.0.9");
        Assert.True(moved.Ok, moved.Message);
        Assert.Equal(33, session.Entity!.X);

        var whispered = await admin.WhisperAsync("대상화면", "운영자 메시지", "admin", "10.0.0.9");
        Assert.True(whispered.Ok);
        Assert.NotNull(transport.Last(RedmoonM.Protocol.Opcode.ChatDelivered));

        await using var db = fixture.NewDbContext();
        Assert.True(db.AuditLogs.Any(a => a.Action == "teleport" && a.IpAddress == "10.0.0.9"));
        Assert.True(AuditChain.Verify(db).Ok);
    }

    [Fact]
    public async Task CharacterDetail_ListsGearSkillsAndQuests()
    {
        using var fixture = new GameFixture();
        var session = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "detail01", "상세캐릭");
        await fixture.Core.LearnSkillAsync(session,
            new RedmoonM.Protocol.Messages.SkillLearnRequest("pikeman_good_01"));
        var admin = new GameServerAdmin(fixture.Core, fixture.DbOptions);

        var detail = await admin.CharacterDetailAsync(session.Player!.CharacterId);

        Assert.NotNull(detail);
        Assert.Equal("상세캐릭", detail!.Name);
        Assert.True(detail.Online);
        Assert.NotEmpty(detail.Inventory);
        Assert.Contains(detail.Skills, s => s.SkillId == "pikeman_good_01");
        Assert.Equal("창병", detail.ClassName);
    }

    [Fact]
    public Task Spawns_ReportLiveCountsPerTemplate()
    {
        using var fixture = new GameFixture();
        var admin = new GameServerAdmin(fixture.Core, fixture.DbOptions);

        var spawns = admin.Spawns(MonsterTemplate.Default);

        Assert.Equal(MonsterTemplate.Default.Count, spawns.Count);
        Assert.All(spawns, s => Assert.True(s.SpawnCount > 0));
        Assert.Contains(spawns, s => s.IsBoss);
        Assert.True(spawns.Sum(s => s.AliveNow) > 0);
        return Task.CompletedTask;
    }

    [Fact]
    public void Metrics_TrackSnapshotsErrorsAndReconnects()
    {
        var metrics = new ServerMetrics();
        metrics.SnapshotSent();
        metrics.SnapshotSent();
        metrics.PacketError();
        metrics.Reconnect();

        Assert.Equal(2, metrics.TotalSnapshots);
        Assert.Equal(1, metrics.TotalPacketErrors);
        Assert.Equal(1, metrics.TotalReconnects);
    }
}
