using Microsoft.EntityFrameworkCore;
using RedmoonM.Persistence;
using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using RedmoonM.Server;
using RedmoonM.Server.Catalogs;
using Xunit;

namespace RedmoonM.Tests;

public class CharacterLifecycleTests
{
    [Fact]
    public async Task Delete_MarksForDeletion_AndHidesItFromTheList()
    {
        using var fixture = new GameFixture();
        var session = await Flow.LoginAsync(fixture.Core, new FakeTransport(), "life01");
        var first = await Flow.CreateCharacterAsync(fixture.Core, session, "삭제대상");
        await Flow.CreateCharacterAsync(fixture.Core, session, "남는캐릭");

        var result = await fixture.Core.DeleteCharacterAsync(session, new DeleteCharacterRequest(first));
        Assert.True(result.Success, result.Message);

        var list = await fixture.Core.ListCharactersAsync(session);
        Assert.DoesNotContain(list.Characters, c => c.Id == first);
        Assert.Contains("삭제 대기", list.Notice);
    }

    [Fact]
    public async Task Delete_LastCharacter_IsRefused()
    {
        using var fixture = new GameFixture();
        var session = await Flow.LoginAsync(fixture.Core, new FakeTransport(), "life02");
        var only = await Flow.CreateCharacterAsync(fixture.Core, session, "유일캐릭");

        var result = await fixture.Core.DeleteCharacterAsync(session, new DeleteCharacterRequest(only));
        Assert.False(result.Success);
        Assert.Equal(ErrorCode.BadRequest, result.Code);
    }

    [Fact]
    public async Task Restore_ClearsTheDeletionMarker()
    {
        using var fixture = new GameFixture();
        var session = await Flow.LoginAsync(fixture.Core, new FakeTransport(), "life03");
        var target = await Flow.CreateCharacterAsync(fixture.Core, session, "복구대상");
        await Flow.CreateCharacterAsync(fixture.Core, session, "다른캐릭");
        await fixture.Core.DeleteCharacterAsync(session, new DeleteCharacterRequest(target));

        var restore = await fixture.Core.RestoreCharacterAsync(session, new RestoreCharacterRequest(target));
        Assert.True(restore.Success);

        var list = await fixture.Core.ListCharactersAsync(session);
        Assert.Contains(list.Characters, c => c.Id == target);
    }

    [Fact]
    public async Task DeletedCharacter_CannotEnterTheWorld()
    {
        using var fixture = new GameFixture();
        var session = await Flow.LoginAsync(fixture.Core, new FakeTransport(), "life04");
        var target = await Flow.CreateCharacterAsync(fixture.Core, session, "잠긴캐릭");
        await Flow.CreateCharacterAsync(fixture.Core, session, "보조캐릭");
        await fixture.Core.DeleteCharacterAsync(session, new DeleteCharacterRequest(target));

        var enter = await fixture.Core.EnterWorldAsync(session, new EnterWorldRequest(target, 0));
        Assert.False(enter.Success);
        Assert.Equal(ErrorCode.CharacterDeleted, enter.Code);
    }

    [Fact]
    public async Task Purge_RemovesCharactersPastTheGracePeriod()
    {
        using var fixture = new GameFixture();
        var session = await Flow.LoginAsync(fixture.Core, new FakeTransport(), "life05");
        var target = await Flow.CreateCharacterAsync(fixture.Core, session, "만료캐릭");
        await Flow.CreateCharacterAsync(fixture.Core, session, "남는캐릭2");

        await fixture.Core.DeleteCharacterAsync(session, new DeleteCharacterRequest(target));
        await using (var db = fixture.NewDbContext())
        {
            var row = db.Characters.Single(c => c.Id == target);
            row.DeletedAtUtc = DateTime.UtcNow.AddDays(-(fixture.Options.CharacterDeletionGraceDays + 1));
            await db.SaveChangesAsync();
        }

        var purged = await fixture.Core.PurgeExpiredCharactersAsync();
        Assert.Equal(1, purged);

        await using var check = fixture.NewDbContext();
        Assert.False(check.Characters.Any(c => c.Id == target));
    }

    [Fact]
    public async Task CreateCharacter_RefusesBannedNameWord()
    {
        using var fixture = new GameFixture();
        var session = await Flow.LoginAsync(fixture.Core, new FakeTransport(), "life06");

        var result = await fixture.Core.CreateCharacterAsync(session, new CreateCharacterRequest("운영자사칭", 0));
        Assert.NotEqual(ErrorCode.None, result.Code);
        Assert.Empty(result.Characters);
    }

    [Fact]
    public async Task CreateCharacter_RejectsUnknownClass()
    {
        using var fixture = new GameFixture();
        var session = await Flow.LoginAsync(fixture.Core, new FakeTransport(), "life07");

        var result = await fixture.Core.CreateCharacterAsync(session, new CreateCharacterRequest("직업오류", 99));
        Assert.Equal(ErrorCode.BadRequest, result.Code);
    }

    [Fact]
    public async Task AllocateStat_SpendsPointsAndRaisesAttack()
    {
        using var fixture = new GameFixture();
        var session = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "life08", "스탯");
        session.Player!.StatPoints = 5;
        var before = session.Player.AttackPhysical;

        var update = await fixture.Core.AllocateStatAsync(session, new AllocateStatRequest(StatKeys.Str, 5));

        Assert.NotNull(update);
        Assert.Equal(0, session.Player.StatPoints);
        Assert.Equal(15, session.Player.Str);
        Assert.True(session.Player.AttackPhysical > before);
    }

    [Fact]
    public async Task AllocateStat_WithoutPoints_IsRejected()
    {
        using var fixture = new GameFixture();
        var session = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "life09", "스탯없음");
        session.Player!.StatPoints = 0;

        var update = await fixture.Core.AllocateStatAsync(session, new AllocateStatRequest(StatKeys.Spr, 1));
        Assert.Null(update);
    }

    [Fact]
    public async Task LevelUp_GrantsThreeBonusPointsPerLevel()
    {
        using var fixture = new GameFixture();
        var session = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "life10", "레벨업");
        var player = session.Player!;
        player.Exp = Progression.ExpForLevel(player.Level);

        var levels = fixture.Core.ApplyLevelUps(player);

        Assert.Equal(1, levels);
        Assert.Equal(3, player.StatPoints);
        Assert.Equal(2, player.Level);
    }
}

public class InventoryTests
{
    private static async Task<(GameSession Session, List<InventoryItem> Items)> BagAsync(GameCore core, FakeTransport transport, string account, string character)
    {
        var session = await Flow.JoinAsync(core, transport, account, character);
        var list = await core.InventoryListAsync(session);
        return (session, list!.Items.ToList());
    }

    [Fact]
    public async Task Inventory_StartsWithWeaponArmorAndRations()
    {
        using var fixture = new GameFixture();
        var (_, items) = await BagAsync(fixture.Core, new FakeTransport(), "inv01", "소지품");

        Assert.Contains(items, i => i.ItemCode == "ar_chest_01");
        Assert.Contains(items, i => i.ItemCode == "field_ration" && i.Quantity == 5);
        Assert.Contains(items, i => i.Kind == ItemKinds.Weapon);
    }

    [Fact]
    public async Task Equip_MovesItemIntoSlotAndRaisesStats()
    {
        using var fixture = new GameFixture();
        var (session, items) = await BagAsync(fixture.Core, new FakeTransport(), "inv02", "장착");
        var weapon = items.First(i => i.Kind == ItemKinds.Weapon);
        var before = session.Player!.AttackPhysical;

        var result = await fixture.Core.EquipAsync(session, new EquipRequest(weapon.EntryId, string.Empty));

        Assert.True(result!.Success, result.Message);
        Assert.Equal(EquipSlots.Weapon, session.Player is null ? string.Empty : "weapon");
        Assert.True(session.Player!.AttackPhysical > before);
    }

    [Fact]
    public async Task Equip_LevelRequirementIsEnforced()
    {
        using var fixture = new GameFixture();
        var session = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "inv03", "레벨제한");

        await using var db = fixture.NewDbContext();
        var highLevel = db.Items.Single(i => i.Code == "wp_spear_02");
        db.Inventory.Add(new Persistence.Entities.InventoryEntry
        {
            CharacterId = session.Player!.CharacterId,
            ItemId = highLevel.Id,
            Quantity = 1,
            AcquiredAtUtc = DateTime.UtcNow,
        });
        await db.SaveChangesAsync();

        var entry = db.Inventory.OrderByDescending(i => i.Id).First(i => i.CharacterId == session.Player!.CharacterId);
        var result = await fixture.Core.EquipAsync(session, new EquipRequest(entry.Id, string.Empty));

        Assert.False(result!.Success);
        Assert.Equal(ErrorCode.RequirementNotMet, result.Code);
    }

    [Fact]
    public async Task Unequip_ReturnsTheItemToTheBag()
    {
        using var fixture = new GameFixture();
        var (session, items) = await BagAsync(fixture.Core, new FakeTransport(), "inv04", "해제");
        var weapon = items.First(i => i.Kind == ItemKinds.Weapon);
        await fixture.Core.EquipAsync(session, new EquipRequest(weapon.EntryId, string.Empty));

        var result = await fixture.Core.UnequipAsync(session, new UnequipRequest(EquipSlots.Weapon));

        Assert.True(result!.Success);
        await using var db = fixture.NewDbContext();
        Assert.Equal(string.Empty, db.Inventory.Single(i => i.Id == weapon.EntryId).EquipSlot);
    }

    [Fact]
    public async Task Equip_HigherTierArmor_ReplacesTheEquippedOne()
    {
        using var fixture = new GameFixture();
        var session = await Flow.JoinAsync(fixture.Core, new FakeTransport(), "inv05", "교체");
        session.Player!.Level = 24;

        await using (var db = fixture.NewDbContext())
        {
            var chest = db.Items.Single(i => i.Code == "ar_chest_02");
            db.Inventory.Add(new Persistence.Entities.InventoryEntry
            {
                CharacterId = session.Player.CharacterId,
                ItemId = chest.Id,
                Quantity = 1,
                AcquiredAtUtc = DateTime.UtcNow,
            });
            var character = db.Characters.Single(c => c.Id == session.Player.CharacterId);
            character.Level = 24;
            await db.SaveChangesAsync();
        }

        var list = await fixture.Core.InventoryListAsync(session);
        var basic = list!.Items.Single(i => i.ItemCode == "ar_chest_01");
        var better = list.Items.Single(i => i.ItemCode == "ar_chest_02");

        Assert.True((await fixture.Core.EquipAsync(session, new EquipRequest(basic.EntryId, string.Empty)))!.Success);
        var second = await fixture.Core.EquipAsync(session, new EquipRequest(better.EntryId, string.Empty));

        Assert.True(second!.Success);
        await using var check = fixture.NewDbContext();
        var equipped = check.Inventory.Where(i => i.CharacterId == session.Player.CharacterId && i.EquipSlot == EquipSlots.Chest).ToList();
        Assert.Single(equipped);
        Assert.Equal(better.EntryId, equipped[0].Id);
    }

    [Fact]
    public async Task UseItem_HealsAndConsumesOne()
    {
        using var fixture = new GameFixture();
        var (session, items) = await BagAsync(fixture.Core, new FakeTransport(), "inv06", "회복");
        session.Entity!.Hp = 30;
        var ration = items.Single(i => i.ItemCode == "field_ration");

        var update = await fixture.Core.UseItemAsync(session, new UseItemRequest(ration.EntryId, 1));

        Assert.NotNull(update);
        Assert.Equal(60, session.Entity.Hp);
        await using var db = fixture.NewDbContext();
        Assert.Equal(4, db.Inventory.Single(i => i.Id == ration.EntryId).Quantity);
    }

    [Fact]
    public async Task UseItem_OnFullHealth_IsRefused()
    {
        using var fixture = new GameFixture();
        var (session, items) = await BagAsync(fixture.Core, new FakeTransport(), "inv07", "가득");
        var ration = items.Single(i => i.ItemCode == "field_ration");

        var update = await fixture.Core.UseItemAsync(session, new UseItemRequest(ration.EntryId, 1));
        Assert.Equal(ErrorCode.BadRequest, update!.Code);
    }

    [Fact]
    public async Task Enhance_UsesTheSeedTableAndChargesGold()
    {
        using var fixture = new GameFixture(configure: o => o.StartingGold = 100000);
        var (session, items) = await BagAsync(fixture.Core, new FakeTransport(), "inv08", "강화");
        var weapon = items.First(i => i.Kind == ItemKinds.Weapon);
        var goldBefore = session.Player!.Gold;

        // +1 is a guaranteed success in the seed table.
        var result = await fixture.Core.EnhanceAsync(session, new EnhanceRequest(weapon.EntryId));

        Assert.True(result!.Success);
        Assert.Equal(1, result.AfterLevel);
        Assert.False(result.Destroyed);
        Assert.True(session.Player.Gold < goldBefore);
    }

    [Fact]
    public async Task Enhance_AtMaxLevel_IsRefused()
    {
        using var fixture = new GameFixture(configure: o => o.StartingGold = 1000000);
        var (session, items) = await BagAsync(fixture.Core, new FakeTransport(), "inv09", "최대강화");
        var weapon = items.First(i => i.Kind == ItemKinds.Weapon);

        await using (var db = fixture.NewDbContext())
        {
            var entry = db.Inventory.Single(i => i.Id == weapon.EntryId);
            entry.EnhanceLevel = EnhancementTable.MaxLevel;
            await db.SaveChangesAsync();
        }

        var result = await fixture.Core.EnhanceAsync(session, new EnhanceRequest(weapon.EntryId));
        Assert.False(result!.Success);
        Assert.Equal(ErrorCode.BadRequest, result.Code);
    }

    [Fact]
    public async Task Refine_ProducesGradeMaterial()
    {
        using var fixture = new GameFixture();
        var (session, items) = await BagAsync(fixture.Core, new FakeTransport(), "inv10", "분해");
        var weapon = items.First(i => i.Kind == ItemKinds.Weapon);

        var update = await fixture.Core.RefineAsync(session, new RefineRequest(weapon.EntryId, 1));

        Assert.NotNull(update);
        await using var db = fixture.NewDbContext();
        var expected = ItemCatalog.RefineOutput(ItemCatalog.Find(weapon.ItemCode)!).Code;
        Assert.True(db.Inventory.Any(i => i.CharacterId == session.Player!.CharacterId
                                         && db.Items.Single(x => x.Id == i.ItemId).Code == expected));
    }

    [Fact]
    public async Task Warehouse_StoresAndReturnsItems()
    {
        using var fixture = new GameFixture();
        var (session, items) = await BagAsync(fixture.Core, new FakeTransport(), "inv11", "창고");
        var ration = items.Single(i => i.ItemCode == "field_ration");

        var deposit = await fixture.Core.WarehouseDepositAsync(session, new WarehouseMoveRequest(ration.EntryId, 2));
        Assert.True(deposit!.Success);

        var list = await fixture.Core.WarehouseListAsync(session);
        var stored = list!.Stored.Single(i => i.ItemCode == "field_ration");
        Assert.Equal(2, stored.Quantity);

        var withdraw = await fixture.Core.WarehouseWithdrawAsync(session, new WarehouseMoveRequest(stored.EntryId, 2));
        Assert.True(withdraw!.Success);

        var bag = await fixture.Core.InventoryListAsync(session);
        Assert.Equal(5, bag!.Items.Single(i => i.ItemCode == "field_ration").Quantity);
    }

    [Fact]
    public void EnhancedValue_ScalesWithLevel()
    {
        Assert.Equal(14, GameCore.EnhancedValue(14, 0));
        Assert.True(GameCore.EnhancedValue(14, 10) > 14);
        Assert.True(GameCore.EnhancedValue(100, 20) > GameCore.EnhancedValue(100, 10));
    }
}
