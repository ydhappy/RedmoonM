namespace RedmoonM.Protocol.Messages;

/// <summary>Item categories shared by the client and the server.</summary>
public static class ItemKinds
{
    public const byte Material = 0;
    public const byte Weapon = 1;
    public const byte Armor = 2;
    public const byte Consume = 3;
    public const byte Quest = 4;
}

/// <summary>Wearable slots. A ring pair is addressed as <see cref="Ring1"/>/<see cref="Ring2"/>.</summary>
public static class EquipSlots
{
    public const string None = "";
    public const string Weapon = "weapon";
    public const string Shield = "shield";
    public const string Chest = "chest";
    public const string Pants = "pants";
    public const string Helm = "helm";
    public const string Gloves = "gloves";
    public const string Boots = "boots";
    public const string Belt = "belt";
    public const string Ring1 = "ring1";
    public const string Ring2 = "ring2";
    public const string Necklace = "necklace";
    public const string Anklet = "anklet";

    public static readonly string[] All =
    {
        Weapon, Shield, Chest, Pants, Helm, Gloves, Boots, Belt, Ring1, Ring2, Necklace, Anklet,
    };

    public static bool IsValid(string slot) => Array.IndexOf(All, slot) >= 0;
}

/// <summary>One owned stack as the client sees it.</summary>
public sealed record InventoryItem(
    long EntryId,
    string ItemCode,
    string Name,
    byte Kind,
    string EquipSlot,
    int Quantity,
    int EnhanceLevel,
    bool Equipped,
    int Attack,
    int Defense,
    int RequiredLevel,
    int SellPrice)
{
    public void Write(PacketWriter w)
    {
        w.WriteInt64(EntryId);
        w.WriteString(ItemCode);
        w.WriteString(Name);
        w.WriteByte(Kind);
        w.WriteString(EquipSlot);
        w.WriteInt32(Quantity);
        w.WriteInt32(EnhanceLevel);
        w.WriteBool(Equipped);
        w.WriteInt32(Attack);
        w.WriteInt32(Defense);
        w.WriteInt32(RequiredLevel);
        w.WriteInt32(SellPrice);
    }

    public static InventoryItem Read(PacketReader r) => new(
        r.ReadInt64(),
        r.ReadString(),
        r.ReadString(),
        r.ReadByte(),
        r.ReadString(),
        r.ReadInt32(),
        r.ReadInt32(),
        r.ReadBool(),
        r.ReadInt32(),
        r.ReadInt32(),
        r.ReadInt32(),
        r.ReadInt32());
}

/// <summary>C→S: ask for the full bag. An empty body is accepted too.</summary>
public sealed record InventoryListRequest(long CharacterId)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteInt64(CharacterId);
        return w.ToArray();
    }

    public static InventoryListRequest Parse(ReadOnlySpan<byte> body) =>
        new(body.Length >= 8 ? new PacketReader(body).ReadInt64() : 0);
}

/// <summary>S→C: the whole bag plus the gold balance.</summary>
public sealed record InventoryListResponse(ErrorCode Code, long Gold, IReadOnlyList<InventoryItem> Items)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteUInt16((ushort)Code);
        w.WriteInt64(Gold);
        w.WriteInt32(Items.Count);
        foreach (var item in Items)
        {
            item.Write(w);
        }

        return w.ToArray();
    }

    public static InventoryListResponse Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        var code = (ErrorCode)r.ReadUInt16();
        var gold = r.ReadInt64();
        var count = r.ReadInt32();
        if (count < 0 || count > 200)
        {
            throw new ProtocolException("inventory size out of range");
        }

        var items = new List<InventoryItem>(count);
        for (var i = 0; i < count; i++)
        {
            items.Add(InventoryItem.Read(r));
        }

        return new InventoryListResponse(code, gold, items);
    }
}

/// <summary>S→C: the entries that changed after an action, with a human readable notice.</summary>
public sealed record InventoryUpdate(ErrorCode Code, string Notice, long Gold, IReadOnlyList<InventoryItem> Changed)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteUInt16((ushort)Code);
        w.WriteString(Notice);
        w.WriteInt64(Gold);
        w.WriteInt32(Changed.Count);
        foreach (var item in Changed)
        {
            item.Write(w);
        }

        return w.ToArray();
    }

    public static InventoryUpdate Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        var code = (ErrorCode)r.ReadUInt16();
        var notice = r.ReadString();
        var gold = r.ReadInt64();
        var count = r.ReadInt32();
        if (count < 0 || count > 200)
        {
            throw new ProtocolException("inventory update size out of range");
        }

        var items = new List<InventoryItem>(count);
        for (var i = 0; i < count; i++)
        {
            items.Add(InventoryItem.Read(r));
        }

        return new InventoryUpdate(code, notice, gold, items);
    }
}

/// <summary>C→S: wear an item. <see cref="Slot"/> empty means "pick the natural slot".</summary>
public sealed record EquipRequest(long EntryId, string Slot)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteInt64(EntryId);
        w.WriteString(Slot);
        return w.ToArray();
    }

    public static EquipRequest Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        var entryId = r.ReadInt64();
        var slot = r.Remaining >= 2 ? r.ReadString() : string.Empty;
        return new EquipRequest(entryId, slot);
    }
}

/// <summary>C→S: take off whatever is worn in a slot.</summary>
public sealed record UnequipRequest(string Slot)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteString(Slot);
        return w.ToArray();
    }

    public static UnequipRequest Parse(ReadOnlySpan<byte> body) => new(new PacketReader(body).ReadString());
}

/// <summary>S→C: wear/remove result. <see cref="Slot"/> is the slot that changed.</summary>
public sealed record EquipResult(bool Success, ErrorCode Code, string Message, string Slot)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteBool(Success);
        w.WriteUInt16((ushort)Code);
        w.WriteString(Message);
        w.WriteString(Slot);
        return w.ToArray();
    }

    public static EquipResult Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new EquipResult(r.ReadBool(), (ErrorCode)r.ReadUInt16(), r.ReadString(), r.ReadString());
    }
}

/// <summary>C→S: consume a stack (potions, food).</summary>
public sealed record UseItemRequest(long EntryId, int Count)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteInt64(EntryId);
        w.WriteInt32(Count);
        return w.ToArray();
    }

    public static UseItemRequest Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new UseItemRequest(r.ReadInt64(), r.ReadInt32());
    }
}

/// <summary>C→S: try +1 on an item (probability table from the seed design values).</summary>
public sealed record EnhanceRequest(long EntryId)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteInt64(EntryId);
        return w.ToArray();
    }

    public static EnhanceRequest Parse(ReadOnlySpan<byte> body) => new(new PacketReader(body).ReadInt64());
}

/// <summary>S→C: enhancement outcome. <see cref="Failed"/> covers "stayed" and "dropped".</summary>
public sealed record EnhanceResult(
    bool Success,
    ErrorCode Code,
    string Message,
    long EntryId,
    int BeforeLevel,
    int AfterLevel,
    bool Destroyed,
    bool Downgraded,
    long GoldSpent)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteBool(Success);
        w.WriteUInt16((ushort)Code);
        w.WriteString(Message);
        w.WriteInt64(EntryId);
        w.WriteInt32(BeforeLevel);
        w.WriteInt32(AfterLevel);
        w.WriteBool(Destroyed);
        w.WriteBool(Downgraded);
        w.WriteInt64(GoldSpent);
        return w.ToArray();
    }

    public static EnhanceResult Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new EnhanceResult(r.ReadBool(), (ErrorCode)r.ReadUInt16(), r.ReadString(),
            r.ReadInt64(), r.ReadInt32(), r.ReadInt32(), r.ReadBool(), r.ReadBool(), r.ReadInt64());
    }
}

/// <summary>C→S: break an item down into materials.</summary>
public sealed record RefineRequest(long EntryId, int Count)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteInt64(EntryId);
        w.WriteInt32(Count);
        return w.ToArray();
    }

    public static RefineRequest Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new RefineRequest(r.ReadInt64(), r.ReadInt32());
    }
}

/// <summary>C→S: open the warehouse (no body needed).</summary>
public sealed record WarehouseListRequest
{
    public byte[] Encode() => Array.Empty<byte>();

    public static WarehouseListRequest Parse(ReadOnlySpan<byte> body) => new();
}

/// <summary>C→S: move a stack between bag and warehouse.</summary>
public sealed record WarehouseMoveRequest(long EntryId, int Count)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteInt64(EntryId);
        w.WriteInt32(Count);
        return w.ToArray();
    }

    public static WarehouseMoveRequest Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new WarehouseMoveRequest(r.ReadInt64(), r.ReadInt32());
    }
}

/// <summary>S→C: both sides of a warehouse visit.</summary>
public sealed record WarehouseListResponse(
    ErrorCode Code,
    IReadOnlyList<InventoryItem> Bag,
    IReadOnlyList<InventoryItem> Stored)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteUInt16((ushort)Code);
        w.WriteInt32(Bag.Count);
        foreach (var item in Bag)
        {
            item.Write(w);
        }

        w.WriteInt32(Stored.Count);
        foreach (var item in Stored)
        {
            item.Write(w);
        }

        return w.ToArray();
    }

    public static WarehouseListResponse Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        var code = (ErrorCode)r.ReadUInt16();
        var bag = ReadItems(r);
        var stored = ReadItems(r);
        return new WarehouseListResponse(code, bag, stored);
    }

    private static List<InventoryItem> ReadItems(PacketReader r)
    {
        var count = r.ReadInt32();
        if (count < 0 || count > 200)
        {
            throw new ProtocolException("warehouse list size out of range");
        }

        var list = new List<InventoryItem>(count);
        for (var i = 0; i < count; i++)
        {
            list.Add(InventoryItem.Read(r));
        }

        return list;
    }
}

/// <summary>S→C: warehouse move outcome.</summary>
public sealed record WarehouseResult(bool Success, ErrorCode Code, string Message, string Direction, string ItemCode, int Quantity)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteBool(Success);
        w.WriteUInt16((ushort)Code);
        w.WriteString(Message);
        w.WriteString(Direction);
        w.WriteString(ItemCode);
        w.WriteInt32(Quantity);
        return w.ToArray();
    }

    public static WarehouseResult Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new WarehouseResult(r.ReadBool(), (ErrorCode)r.ReadUInt16(), r.ReadString(), r.ReadString(), r.ReadString(), r.ReadInt32());
    }
}
