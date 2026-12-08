using Microsoft.EntityFrameworkCore;
using RedmoonM.Persistence;
using RedmoonM.Persistence.Entities;
using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using RedmoonM.Server.Catalogs;
using RedmoonM.Server.Combat;
using RedmoonM.Server.Mvp;

namespace RedmoonM.Server;

/// <summary>Inventory, equipment, enhancement, refining and the warehouse.</summary>
public sealed partial class GameCore
{
    // ---------------------------------------------------------------- list

    public async Task<InventoryListResponse?> InventoryListAsync(GameSession session, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.InventoryList))
        {
            return null;
        }

        await using var db = new GameDbContext(_dbOptions);
        var items = await LoadInventoryAsync(db, session.Player!.CharacterId, ct);
        var response = new InventoryListResponse(ErrorCode.None, session.Player.Gold, items);
        Send(session, Opcode.InventoryListResult, response.Encode());
        return response;
    }

    // ---------------------------------------------------------------- equip

    public async Task<EquipResult?> EquipAsync(GameSession session, EquipRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.EquipItem))
        {
            return null;
        }

        if (session.Trade is not null)
        {
            return EquipResultOrError(session, ErrorCode.TradeBusy, "거래 중에는 장비를 바꿀 수 없습니다", EquipSlots.None);
        }

        await using var db = new GameDbContext(_dbOptions);
        var entry = await FindEntryAsync(db, session.Player!.CharacterId, request.EntryId, ct);
        if (entry is null)
        {
            return EquipResultOrError(session, ErrorCode.ItemNotFound, ErrorCodeText.Describe(ErrorCode.ItemNotFound), EquipSlots.None);
        }

        var item = await db.Items.FirstOrDefaultAsync(i => i.Id == entry.ItemId, ct);
        var definition = ItemCatalog.Find(item?.Code);
        if (item is null || definition is null || !definition.Equippable)
        {
            return EquipResultOrError(session, ErrorCode.ItemNotUsable, "장비할 수 없는 아이템입니다", EquipSlots.None);
        }

        if (session.Player.Level < definition.RequiredLevel)
        {
            return EquipResultOrError(session, ErrorCode.RequirementNotMet,
                $"레벨 {definition.RequiredLevel} 이상 착용할 수 있습니다", EquipSlots.None);
        }

        var classDef = ClassCatalog.ById(session.Player.Class);
        if (!definition.UsableBy(classDef.ClassId))
        {
            return EquipResultOrError(session, ErrorCode.RequirementNotMet, "이 직업은 착용할 수 없습니다", EquipSlots.None);
        }

        var candidates = definition.SlotCandidates;
        var slot = !string.IsNullOrEmpty(request.Slot) && candidates.Contains(request.Slot)
            ? request.Slot
            : candidates.FirstOrDefault(s => !IsSlotUsed(db, session.Player.CharacterId, s)) ?? candidates[0];

        if (!EquipSlots.IsValid(slot))
        {
            return EquipResultOrError(session, ErrorCode.BadRequest, "알 수 없는 장비 부위입니다", EquipSlots.None);
        }

        // Swap: whatever sits in the target slot goes back to the bag.
        var existing = await db.Inventory.FirstOrDefaultAsync(
            i => i.CharacterId == session.Player.CharacterId && i.EquipSlot == slot && i.Id != entry.Id, ct);
        if (existing is not null)
        {
            existing.EquipSlot = string.Empty;
        }

        entry.EquipSlot = slot;
        await db.SaveChangesAsync(ct);
        await RecomputeStatsAsync(db, session, session.Player, ct);

        var inventory = await LoadInventoryAsync(db, session.Player.CharacterId, ct);
        Send(session, Opcode.InventoryUpdate, new InventoryUpdate(ErrorCode.None,
            $"{item.Name} 장착", session.Player.Gold, inventory).Encode());
        Send(session, Opcode.StatUpdate, BuildStatUpdate(session).Encode());
        await SaveCharacterAsync(session, ct);

        var result = new EquipResult(true, ErrorCode.None, $"{item.Name} 장착", slot);
        Send(session, Opcode.EquipResult, result.Encode());
        return result;
    }

    public async Task<EquipResult?> UnequipAsync(GameSession session, UnequipRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.UnequipItem))
        {
            return null;
        }

        if (!EquipSlots.IsValid(request.Slot))
        {
            return EquipResultOrError(session, ErrorCode.BadRequest, "알 수 없는 장비 부위입니다", request.Slot);
        }

        await using var db = new GameDbContext(_dbOptions);
        var entry = await db.Inventory.FirstOrDefaultAsync(
            i => i.CharacterId == session.Player!.CharacterId && i.EquipSlot == request.Slot, ct);
        if (entry is null)
        {
            return EquipResultOrError(session, ErrorCode.ItemNotFound, "해당 부위에 장비가 없습니다", request.Slot);
        }

        entry.EquipSlot = string.Empty;
        await db.SaveChangesAsync(ct);
        await RecomputeStatsAsync(db, session, session.Player!, ct);

        var item = await db.Items.FirstAsync(i => i.Id == entry.ItemId, ct);
        var inventory = await LoadInventoryAsync(db, session.Player!.CharacterId, ct);
        Send(session, Opcode.InventoryUpdate, new InventoryUpdate(ErrorCode.None, $"{item.Name} 해제",
            session.Player.Gold, inventory).Encode());
        Send(session, Opcode.StatUpdate, BuildStatUpdate(session).Encode());

        var result = new EquipResult(true, ErrorCode.None, $"{item.Name} 해제", request.Slot);
        Send(session, Opcode.EquipResult, result.Encode());
        return result;
    }

    private static bool IsSlotUsed(GameDbContext db, long characterId, string slot) =>
        db.Inventory.Any(i => i.CharacterId == characterId && i.EquipSlot == slot);

    /// <summary>
    /// MVP 소모품: effect.hp/effect.mp 만큼 회복하고 1개 소모한다. 이미 가득 차 있으면 쓰지 않는다.
    /// </summary>
    private async Task<InventoryUpdate?> UseMvpConsumableAsync(GameSession session, GameDbContext db,
        InventoryEntry entry, Item item, Seeding.MvpItemDef definition, int count, CancellationToken ct)
    {
        var healHp = definition.Effect.TryGetValue("hp", out var hp) ? hp : 0;
        var healMp = definition.Effect.TryGetValue("mp", out var mp) ? mp : 0;
        var player = session.Player!;

        var beforeHp = session.Entity?.Hp ?? player.Hp;
        var beforeMp = player.Mp;
        var afterHp = healHp > 0 ? Math.Min(player.MaxHp, beforeHp + healHp) : beforeHp;
        var afterMp = healMp > 0 ? Math.Min(player.MaxMp, beforeMp + healMp) : beforeMp;

        if (afterHp == beforeHp && afterMp == beforeMp)
        {
            return InventoryError(session, ErrorCode.BadRequest, "이미 가득 차 있습니다");
        }

        if (session.Entity is not null)
        {
            session.Entity.Hp = afterHp;
            session.Entity.Mp = afterMp;
        }

        player.Hp = afterHp;
        player.Mp = afterMp;
        await ConsumeAsync(db, entry, count, ct);
        await db.SaveChangesAsync(ct);

        var notice = $"{item.Name} x{count} 사용";
        if (afterHp != beforeHp)
        {
            notice += $" · HP +{afterHp - beforeHp}";
        }

        if (afterMp != beforeMp)
        {
            notice += $" · MP +{afterMp - beforeMp}";
        }

        return await SendInventoryUpdate(session, db, notice, ct);
    }

    private EquipResult EquipResultOrError(GameSession session, ErrorCode code, string message, string slot)
    {
        SendError(session, code, Opcode.EquipItem, message);
        var result = new EquipResult(false, code, message, slot);
        Send(session, Opcode.EquipResult, result.Encode());
        return result;
    }

    // ---------------------------------------------------------------- use

    public async Task<InventoryUpdate?> UseItemAsync(GameSession session, UseItemRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.UseItem))
        {
            return null;
        }

        await using var db = new GameDbContext(_dbOptions);
        var entry = await FindEntryAsync(db, session.Player!.CharacterId, request.EntryId, ct);
        if (entry is null)
        {
            return InventoryError(session, ErrorCode.ItemNotFound, "아이템을 찾을 수 없습니다");
        }

        var item = await db.Items.FirstAsync(i => i.Id == entry.ItemId, ct);
        var count = Math.Clamp(request.Count <= 0 ? 1 : request.Count, 1, entry.Quantity);

        if (entry.EquipSlot.Length > 0)
        {
            return InventoryError(session, ErrorCode.BadRequest, "장착 중인 장비는 사용할 수 없습니다");
        }

        // MVP 프로필: 소모품은 seed-mvp 의 effect(hp/mp)를 그대로 적용한다.
        var mvpItem = MvpProfile.Catalog?.ItemByCode(item.Code);
        if (mvpItem is not null && mvpItem.Kind == "consume" && mvpItem.Effect.Count > 0)
        {
            return await UseMvpConsumableAsync(session, db, entry, item, mvpItem, count, ct);
        }

        switch (item.Code)
        {
            case "field_ration":
            {                var heal = 30 * count;
                var maxHp = session.Player.MaxHp;
                var before = session.Entity?.Hp ?? session.Player.Hp;
                var after = Math.Min(maxHp, before + heal);
                if (after == before)
                {
                    return InventoryError(session, ErrorCode.BadRequest, "이미 체력이 가득합니다");
                }

                if (session.Entity is not null)
                {
                    session.Entity.Hp = after;
                }

                session.Player.Hp = after;
                await ConsumeAsync(db, entry, count, ct);
                await db.SaveChangesAsync(ct);
                session.PendingEvents.Add($"비상 식량 사용 · HP +{after - before}");
                return await SendInventoryUpdate(session, db, $"{item.Name} x{count} 사용 · HP +{after - before}", ct);
            }

            case "moon_shard":
            case "tide_shard":
            case "ash_dust":
                return InventoryError(session, ErrorCode.ItemNotUsable, "재료 아이템은 사용할 수 없습니다");

            default:
                return InventoryError(session, ErrorCode.ItemNotUsable, "지금은 사용할 수 없는 아이템입니다");
        }
    }

    // ---------------------------------------------------------------- enhance

    public async Task<EnhanceResult?> EnhanceAsync(GameSession session, EnhanceRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.EnhanceItem))
        {
            return null;
        }

        await using var db = new GameDbContext(_dbOptions);
        var entry = await FindEntryAsync(db, session.Player!.CharacterId, request.EntryId, ct);
        if (entry is null)
        {
            return EnhanceError(session, ErrorCode.ItemNotFound, "아이템을 찾을 수 없습니다", 0, 0);
        }

        var item = await db.Items.FirstAsync(i => i.Id == entry.ItemId, ct);
        var definition = ItemCatalog.Find(item.Code);
        if (definition is null || !definition.Equippable)
        {
            return EnhanceError(session, ErrorCode.ItemNotUsable, "장비만 강화할 수 있습니다", entry.Id, entry.EnhanceLevel);
        }

        if (entry.EnhanceLevel >= EnhancementTable.MaxLevel)
        {
            return EnhanceError(session, ErrorCode.BadRequest, $"강화 한도(+{EnhancementTable.MaxLevel})입니다", entry.Id, entry.EnhanceLevel);
        }

        var before = entry.EnhanceLevel;
        var next = before + 1;
        var cost = ItemCatalog.EnhanceCost(definition, before);
        if (session.Player.Gold < cost)
        {
            return EnhanceError(session, ErrorCode.NotEnoughGold, $"골드가 부족합니다 (필요 {cost})", entry.Id, before);
        }

        session.Player.Gold -= cost;
        var outcome = EnhancementTable.Roll(next, _random);
        var destroyed = false;
        var downgraded = false;

        if (outcome.Success)
        {
            entry.EnhanceLevel = next;
        }
        else if (outcome.Destroyed)
        {
            destroyed = true;
            db.Inventory.Remove(entry);
        }
        else if (outcome.Downgraded && before > 0)
        {
            downgraded = true;
            entry.EnhanceLevel = before - 1;
        }

        await db.SaveChangesAsync(ct);
        await RecomputeStatsAsync(db, session, session.Player, ct);

        var after = destroyed ? 0 : entry.EnhanceLevel;
        var message = destroyed
            ? $"{item.Name} 강화 실패로 파괴되었습니다"
            : outcome.Success
                ? $"{item.Name} +{after} 강화 성공"
                : downgraded
                    ? $"{item.Name} 강화 실패 · +{after}로 하락"
                    : $"{item.Name} 강화 실패 · 유지";

        var result = new EnhanceResult(outcome.Success, ErrorCode.None, message, entry.Id, before, after,
            destroyed, downgraded, cost);
        Send(session, Opcode.EnhanceResult, result.Encode());

        var inventory = await LoadInventoryAsync(db, session.Player.CharacterId, ct);
        Send(session, Opcode.InventoryUpdate, new InventoryUpdate(ErrorCode.None, message, session.Player.Gold, inventory).Encode());
        Send(session, Opcode.StatUpdate, BuildStatUpdate(session).Encode());
        await SaveCharacterAsync(session, ct);
        return result;
    }

    private EnhanceResult EnhanceError(GameSession session, ErrorCode code, string message, long entryId, int level)
    {
        SendError(session, code, Opcode.EnhanceItem, message);
        var result = new EnhanceResult(false, code, message, entryId, level, level, false, false, 0);
        Send(session, Opcode.EnhanceResult, result.Encode());
        return result;
    }

    // ---------------------------------------------------------------- refine (분해)

    public async Task<InventoryUpdate?> RefineAsync(GameSession session, RefineRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.RefineItem))
        {
            return null;
        }

        await using var db = new GameDbContext(_dbOptions);
        var entry = await FindEntryAsync(db, session.Player!.CharacterId, request.EntryId, ct);
        if (entry is null)
        {
            return InventoryError(session, ErrorCode.ItemNotFound, "아이템을 찾을 수 없습니다");
        }

        var item = await db.Items.FirstAsync(i => i.Id == entry.ItemId, ct);
        var definition = ItemCatalog.Find(item.Code);
        if (definition is null || !definition.Equippable)
        {
            return InventoryError(session, ErrorCode.ItemNotUsable, "장비만 분해할 수 있습니다");
        }

        if (entry.EquipSlot.Length > 0)
        {
            return InventoryError(session, ErrorCode.BadRequest, "장착 중인 장비는 분해할 수 없습니다");
        }

        var count = Math.Clamp(request.Count <= 0 ? 1 : request.Count, 1, entry.Quantity);
        var (code, perItem) = ItemCatalog.RefineOutput(definition);
        var produced = perItem * count;

        entry.Quantity -= count;
        if (entry.Quantity <= 0)
        {
            db.Inventory.Remove(entry);
        }

        var (ok, resultCode, message, _) = await AddItemAsync(db, session.Player.CharacterId, code, produced, ct);
        if (!ok)
        {
            return InventoryError(session, resultCode, message);
        }

        await db.SaveChangesAsync(ct);
        var notice = $"{item.Name} x{count} 분해 → {code} x{produced}";
        session.PendingEvents.Add(notice);
        return await SendInventoryUpdate(session, db, notice, ct);
    }

    // ---------------------------------------------------------------- warehouse

    public async Task<WarehouseListResponse?> WarehouseListAsync(GameSession session, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.WarehouseList))
        {
            return null;
        }

        await using var db = new GameDbContext(_dbOptions);
        var characterId = session.Player!.CharacterId;
        var bag = await LoadInventoryAsync(db, characterId, ct);
        var stored = await LoadWarehouseAsync(db, characterId, ct);
        var response = new WarehouseListResponse(ErrorCode.None, bag, stored);
        Send(session, Opcode.WarehouseListResult, response.Encode());
        return response;
    }

    public async Task<WarehouseResult?> WarehouseDepositAsync(GameSession session, WarehouseMoveRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.WarehouseDeposit))
        {
            return null;
        }

        await using var db = new GameDbContext(_dbOptions);
        var characterId = session.Player!.CharacterId;
        var entry = await FindEntryAsync(db, characterId, request.EntryId, ct);
        if (entry is null)
        {
            return WarehouseError(session, ErrorCode.ItemNotFound, "아이템을 찾을 수 없습니다", "deposit");
        }

        if (entry.EquipSlot.Length > 0)
        {
            return WarehouseError(session, ErrorCode.BadRequest, "장착 중인 장비는 보관할 수 없습니다", "deposit");
        }

        var count = Math.Clamp(request.Count <= 0 ? entry.Quantity : request.Count, 1, entry.Quantity);
        var stored = await db.Warehouse.FirstOrDefaultAsync(w => w.CharacterId == characterId && w.ItemId == entry.ItemId, ct);
        if (stored is null)
        {
            var slots = await db.Warehouse.CountAsync(w => w.CharacterId == characterId, ct);
            if (slots >= _options.MaxWarehouseSlots)
            {
                return WarehouseError(session, ErrorCode.InventoryFull, "창고가 가득 찼습니다", "deposit");
            }

            db.Warehouse.Add(new WarehouseEntry
            {
                CharacterId = characterId,
                ItemId = entry.ItemId,
                Quantity = count,
                EnhanceLevel = entry.EnhanceLevel,
                StoredAtUtc = DateTime.UtcNow,
            });
        }
        else
        {
            stored.Quantity += count;
        }

        entry.Quantity -= count;
        if (entry.Quantity <= 0)
        {
            db.Inventory.Remove(entry);
        }

        await db.SaveChangesAsync(ct);
        var item = await db.Items.FirstAsync(i => i.Id == entry.ItemId, ct);
        var result = new WarehouseResult(true, ErrorCode.None, $"{item.Name} x{count} 보관", "deposit", item.Code, count);
        Send(session, Opcode.WarehouseResult, result.Encode());
        return result;
    }

    public async Task<WarehouseResult?> WarehouseWithdrawAsync(GameSession session, WarehouseMoveRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.WarehouseWithdraw))
        {
            return null;
        }

        await using var db = new GameDbContext(_dbOptions);
        var characterId = session.Player!.CharacterId;
        var stored = await db.Warehouse.FirstOrDefaultAsync(w => w.CharacterId == characterId && w.Id == request.EntryId, ct);
        if (stored is null)
        {
            return WarehouseError(session, ErrorCode.ItemNotFound, "창고에서 아이템을 찾을 수 없습니다", "withdraw");
        }

        var item = await db.Items.FirstAsync(i => i.Id == stored.ItemId, ct);
        var count = Math.Clamp(request.Count <= 0 ? stored.Quantity : request.Count, 1, stored.Quantity);
        var (ok, code, message, _) = await AddItemAsync(db, characterId, item.Code, count, ct);
        if (!ok)
        {
            return WarehouseError(session, code, message, "withdraw");
        }

        stored.Quantity -= count;
        if (stored.Quantity <= 0)
        {
            db.Warehouse.Remove(stored);
        }

        await db.SaveChangesAsync(ct);
        var result = new WarehouseResult(true, ErrorCode.None, $"{item.Name} x{count} 꺼내기", "withdraw", item.Code, count);
        Send(session, Opcode.WarehouseResult, result.Encode());
        return result;
    }

    private WarehouseResult WarehouseError(GameSession session, ErrorCode code, string message, string direction)
    {
        SendError(session, code, direction == "deposit" ? Opcode.WarehouseDeposit : Opcode.WarehouseWithdraw, message);
        var result = new WarehouseResult(false, code, message, direction, string.Empty, 0);
        Send(session, Opcode.WarehouseResult, result.Encode());
        return result;
    }

    // ---------------------------------------------------------------- shared helpers

    internal bool RequireWorld(GameSession session, Opcode opcode)
    {
        if (session.InWorld && session.Player is not null && session.Entity is not null)
        {
            return true;
        }

        SendError(session, ErrorCode.NotInWorld, opcode);
        return false;
    }

    internal async Task<InventoryEntry?> FindEntryAsync(GameDbContext db, long characterId, long entryId, CancellationToken ct) =>
        await db.Inventory.FirstOrDefaultAsync(i => i.CharacterId == characterId && i.Id == entryId, ct);

    internal async Task<List<InventoryItem>> LoadInventoryAsync(GameDbContext db, long characterId, CancellationToken ct)
    {
        var rows = await db.Inventory
            .Where(i => i.CharacterId == characterId)
            .OrderBy(i => i.EquipSlot.Length > 0 ? 0 : 1)
            .ThenBy(i => i.Id)
            .Join(db.Items, i => i.ItemId, item => item.Id, (i, item) => new { i, item })
            .ToListAsync(ct);

        return rows.Select(r => ToInventoryItem(r.i, r.item)).ToList();
    }

    private async Task<List<InventoryItem>> LoadWarehouseAsync(GameDbContext db, long characterId, CancellationToken ct)
    {
        var rows = await db.Warehouse
            .Where(w => w.CharacterId == characterId)
            .OrderBy(w => w.Id)
            .Join(db.Items, w => w.ItemId, item => item.Id, (w, item) => new { w, item })
            .ToListAsync(ct);

        return rows.Select(r => new InventoryItem(r.w.Id, r.item.Code, r.item.Name, r.item.Kind,
            r.w.EnhanceLevel > 0 ? $"+{r.w.EnhanceLevel}" : string.Empty, r.w.Quantity, r.w.EnhanceLevel, false,
            EnhancedValue(ItemCatalog.Find(r.item.Code)?.Attack ?? r.item.Attack, r.w.EnhanceLevel),
            EnhancedValue(ItemCatalog.Find(r.item.Code)?.Defense ?? r.item.Defense, r.w.EnhanceLevel),
            ItemCatalog.Find(r.item.Code)?.RequiredLevel ?? 1,
            ItemCatalog.Find(r.item.Code)?.SellPrice ?? r.item.SellPrice)).ToList();
    }

    internal InventoryItem ToInventoryItem(InventoryEntry entry, Item item)
    {
        var definition = ItemCatalog.Find(item.Code);
        return new InventoryItem(
            entry.Id,
            item.Code,
            item.Name,
            item.Kind,
            definition?.Slot ?? string.Empty,
            entry.Quantity,
            entry.EnhanceLevel,
            entry.EquipSlot.Length > 0,
            EnhancedValue(definition?.Attack ?? item.Attack, entry.EnhanceLevel),
            EnhancedValue(definition?.Defense ?? item.Defense, entry.EnhanceLevel),
            definition?.RequiredLevel ?? 1,
            definition?.SellPrice ?? item.SellPrice);
    }

    /// <summary>
    /// Adds a stack, respecting stack size and the bag slot limit. Returns the entry that changed.
    /// Callers save the context.
    /// </summary>
    internal async Task<(bool Ok, ErrorCode Code, string Message, InventoryEntry? Entry)> AddItemAsync(
        GameDbContext db, long characterId, string code, int quantity, CancellationToken ct)
    {
        var item = await db.Items.FirstOrDefaultAsync(i => i.Code == code, ct);
        if (item is null || quantity <= 0)
        {
            return (false, ErrorCode.ItemNotFound, $"아이템 코드 '{code}'를 찾을 수 없습니다", null);
        }

        var definition = ItemCatalog.Find(code);
        var maxStack = Math.Max(1, definition?.MaxStack ?? item.MaxStack);
        var entry = await db.Inventory.FirstOrDefaultAsync(i => i.CharacterId == characterId && i.ItemId == item.Id, ct);

        if (entry is null)
        {
            var slots = await db.Inventory.CountAsync(i => i.CharacterId == characterId, ct);
            if (slots >= _options.MaxInventorySlots && quantity > maxStack)
            {
                return (false, ErrorCode.InventoryFull, "소지품 칸이 가득 찼습니다", null);
            }

            if (slots >= _options.MaxInventorySlots)
            {
                return (false, ErrorCode.InventoryFull, "소지품 칸이 가득 찼습니다", null);
            }

            entry = new InventoryEntry
            {
                CharacterId = characterId,
                ItemId = item.Id,
                Quantity = Math.Min(quantity, maxStack),
                AcquiredAtUtc = DateTime.UtcNow,
            };
            db.Inventory.Add(entry);
        }
        else
        {
            if (!definition!.Stackable && entry.Quantity + quantity > 1)
            {
                return (false, ErrorCode.InventoryFull, "같은 장비를 더 가질 수 없습니다", null);
            }

            entry.Quantity = Math.Min(maxStack, entry.Quantity + quantity);
        }

        return (true, ErrorCode.None, "ok", entry);
    }

    /// <summary>Removes a quantity of an item by code; returns false when the bag does not hold enough.</summary>
    internal async Task<bool> RemoveItemAsync(GameDbContext db, long characterId, string code, int quantity, CancellationToken ct)
    {
        var item = await db.Items.FirstOrDefaultAsync(i => i.Code == code, ct);
        if (item is null)
        {
            return false;
        }

        var entry = await db.Inventory.FirstOrDefaultAsync(i => i.CharacterId == characterId && i.ItemId == item.Id, ct);
        if (entry is null || entry.Quantity < quantity)
        {
            return false;
        }

        entry.Quantity -= quantity;
        if (entry.Quantity <= 0)
        {
            db.Inventory.Remove(entry);
        }

        return true;
    }

    internal async Task ConsumeAsync(GameDbContext db, InventoryEntry entry, int quantity, CancellationToken ct)
    {
        entry.Quantity -= quantity;
        if (entry.Quantity <= 0)
        {
            db.Inventory.Remove(entry);
        }

        await Task.CompletedTask;
    }

    internal async Task<InventoryUpdate?> SendInventoryUpdate(GameSession session, GameDbContext db, string notice, CancellationToken ct)
    {
        var inventory = await LoadInventoryAsync(db, session.Player!.CharacterId, ct);
        var update = new InventoryUpdate(ErrorCode.None, notice, session.Player.Gold, inventory);
        Send(session, Opcode.InventoryUpdate, update.Encode());
        await SaveCharacterAsync(session, ct);
        return update;
    }

    private InventoryUpdate InventoryError(GameSession session, ErrorCode code, string message)
    {
        SendError(session, code, Opcode.InventoryList, message);
        var update = new InventoryUpdate(code, message, session.Player?.Gold ?? 0, Array.Empty<InventoryItem>());
        Send(session, Opcode.InventoryUpdate, update.Encode());
        return update;
    }
}
