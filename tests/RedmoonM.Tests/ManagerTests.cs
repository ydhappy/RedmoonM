using Microsoft.EntityFrameworkCore;
using RedmoonM.Manager;
using RedmoonM.Persistence;
using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using Xunit;

namespace RedmoonM.Tests;

public class ManagerTests
{
    private static AdminPrincipal Admin() => new("admin", "admin", "token-admin", DateTimeOffset.UtcNow.AddHours(1));

    private static AdminPrincipal Gm() => new("gm01", "GM", "token-gm", DateTimeOffset.UtcNow.AddHours(1));

    private static ManagerOperations CreateOperations(GameFixture fixture, out string backupDirectory)
    {
        backupDirectory = Path.Combine(Path.GetTempPath(), $"rm-backup-{Guid.NewGuid():N}");
        Directory.CreateDirectory(backupDirectory);
        return new ManagerOperations(fixture.DbOptions, new ManagerPaths(fixture.DatabasePath, backupDirectory));
    }

    [Fact]
    public void Policy_RejectsAnonymousCaller()
    {
        Assert.Equal(AdminPolicy.Unauthorized, AdminPolicy.Check(null, adminOnly: false));
        Assert.Equal(AdminPolicy.Unauthorized, AdminPolicy.Check(null, adminOnly: true));
    }

    [Fact]
    public void Policy_AllowsGmOnReadEndpoints()
    {
        Assert.Equal(AdminPolicy.Ok, AdminPolicy.Check(Gm(), adminOnly: false));
    }

    [Fact]
    public void Policy_ForbidsGmOnAdminEndpoints()
    {
        Assert.Equal(AdminPolicy.Forbidden, AdminPolicy.Check(Gm(), adminOnly: true));
    }

    [Fact]
    public void Policy_AllowsAdminEverywhere()
    {
        Assert.Equal(AdminPolicy.Ok, AdminPolicy.Check(Admin(), adminOnly: true));
        Assert.Equal(AdminPolicy.Ok, AdminPolicy.Check(Admin(), adminOnly: false));
    }

    [Fact]
    public async Task Grant_AddsGoldAndWritesAuditLog()
    {
        using var fixture = new GameFixture();
        var ops = CreateOperations(fixture, out _);
        await Flow.JoinAsync(fixture.Core, new FakeTransport(), "grant01", "보상");

        var result = await ops.GrantAsync(Admin(), "보상", null, 0, 500_000, "접속 장애 보상");

        Assert.True(result.Ok, result.Message);
        await using var db = fixture.NewDbContext();
        var character = await db.Characters.SingleAsync(c => c.Name == "보상");
        Assert.Equal(500_000, character.Gold);

        var audit = await db.AuditLogs.SingleAsync();
        Assert.Equal("grant", audit.Action);
        Assert.Equal("admin", audit.OperatorName);
        Assert.Equal("admin", audit.OperatorRole);
        Assert.Equal("보상", audit.TargetName);
        Assert.Equal("접속 장애 보상", audit.Reason);
        Assert.Contains("500000", audit.Detail);
    }

    [Fact]
    public async Task Grant_AddsItemStack()
    {
        using var fixture = new GameFixture();
        var ops = CreateOperations(fixture, out _);
        await Flow.JoinAsync(fixture.Core, new FakeTransport(), "grant02", "아이템");

        var result = await ops.GrantAsync(Admin(), "아이템", "iron_sword", 2, 0, "이벤트 지급");

        Assert.True(result.Ok, result.Message);
        await using var db = fixture.NewDbContext();
        var stack = await db.Inventory
            .Join(db.Items, i => i.ItemId, item => item.Id, (i, item) => new { i, item })
            .SingleAsync(x => x.item.Code == "iron_sword");
        Assert.Equal(2, stack.i.Quantity);
    }

    [Fact]
    public async Task Grant_WithoutReason_Fails()
    {
        using var fixture = new GameFixture();
        var ops = CreateOperations(fixture, out _);
        await Flow.JoinAsync(fixture.Core, new FakeTransport(), "grant03", "사유없음");

        var result = await ops.GrantAsync(Admin(), "사유없음", null, 0, 100, " ");

        Assert.False(result.Ok);
        await using var db = fixture.NewDbContext();
        Assert.Equal(0, await db.AuditLogs.CountAsync());
    }

    [Fact]
    public async Task Grant_UnknownCharacter_Fails()
    {
        using var fixture = new GameFixture();
        var ops = CreateOperations(fixture, out _);

        var result = await ops.GrantAsync(Admin(), "없는캐릭터", null, 0, 100, "테스트");

        Assert.False(result.Ok);
        Assert.Contains("찾을 수 없습니다", result.Message);
    }

    [Fact]
    public async Task Ban_PreventsLoginAndIsAudited()
    {
        using var fixture = new GameFixture();
        var ops = CreateOperations(fixture, out _);
        var session = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "ban01", "차단대상");

        var ban = await ops.BanAsync(Admin(), session.AccountId, "비정상 접속");
        Assert.True(ban.Ok, ban.Message);

        var login = await fixture.Core.LoginAsync(new LoginRequest("ban01", "password1", string.Empty), new FakeTransport());
        Assert.False(login.Success);
        Assert.Equal(ErrorCode.AccountBanned, login.Code);

        await using var db = fixture.NewDbContext();
        var audit = await db.AuditLogs.SingleAsync(a => a.Action == "ban");
        Assert.Equal("ban01", audit.TargetName);
        Assert.Equal("비정상 접속", audit.Reason);
    }

    [Fact]
    public async Task Unban_RestoresLogin()
    {
        using var fixture = new GameFixture();
        var ops = CreateOperations(fixture, out _);
        var session = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "ban02", "복구대상");

        await ops.BanAsync(Admin(), session.AccountId, "오탐");
        await ops.UnbanAsync(Admin(), session.AccountId, "오탐 해제");

        var login = await fixture.Core.LoginAsync(new LoginRequest("ban02", "password1", string.Empty), new FakeTransport());
        Assert.True(login.Success);
    }

    [Fact]
    public async Task Backup_CreatesSnapshotFileAndAuditEntry()
    {
        using var fixture = new GameFixture();
        var ops = CreateOperations(fixture, out var backupDirectory);
        await Flow.JoinAsync(fixture.Core, new FakeTransport(), "backup01", "백업");

        var result = await ops.BackupAsync(Admin());

        Assert.True(result.Ok, result.Message);
        var files = Directory.GetFiles(backupDirectory, "*.db");
        Assert.Single(files);
        Assert.True(new FileInfo(files[0]).Length > 0);

        await using var db = fixture.NewDbContext();
        Assert.Equal(1, await db.AuditLogs.CountAsync(a => a.Action == "backup"));
        Assert.Single(ops.ListBackups());
    }
}
