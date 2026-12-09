namespace Eldarn.Protocol.Messages;

// ------------------------------------------------------------------ mail

/// <summary>One mailbox row. Expiry is absolute so the client can grey out expired mail.</summary>
public sealed record MailSummary(
    long MailId,
    string Subject,
    string SentBy,
    long Gold,
    string ItemCode,
    string ItemName,
    int ItemQuantity,
    bool IsRead,
    bool IsClaimed,
    bool IsExpired,
    long ExpiresInSeconds)
{
    public void Write(PacketWriter w)
    {
        w.WriteInt64(MailId);
        w.WriteString(Subject);
        w.WriteString(SentBy);
        w.WriteInt64(Gold);
        w.WriteString(ItemCode);
        w.WriteString(ItemName);
        w.WriteInt32(ItemQuantity);
        w.WriteBool(IsRead);
        w.WriteBool(IsClaimed);
        w.WriteBool(IsExpired);
        w.WriteInt64(ExpiresInSeconds);
    }

    public static MailSummary Read(PacketReader r) => new(
        r.ReadInt64(),
        r.ReadString(),
        r.ReadString(),
        r.ReadInt64(),
        r.ReadString(),
        r.ReadString(),
        r.ReadInt32(),
        r.ReadBool(),
        r.ReadBool(),
        r.ReadBool(),
        r.ReadInt64());
}

public sealed record MailListResponse(ErrorCode Code, int Unread, int Capacity, IReadOnlyList<MailSummary> Mails)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteUInt16((ushort)Code);
        w.WriteInt32(Unread);
        w.WriteInt32(Capacity);
        w.WriteInt32(Mails.Count);
        foreach (var mail in Mails)
        {
            mail.Write(w);
        }

        return w.ToArray();
    }

    public static MailListResponse Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        var code = (ErrorCode)r.ReadUInt16();
        var unread = r.ReadInt32();
        var capacity = r.ReadInt32();
        var count = r.ReadInt32();
        if (count < 0 || count > 100)
        {
            throw new ProtocolException("mail list size out of range");
        }

        var list = new List<MailSummary>(count);
        for (var i = 0; i < count; i++)
        {
            list.Add(MailSummary.Read(r));
        }

        return new MailListResponse(code, unread, capacity, list);
    }
}

/// <summary>One attachment in a mail body. Gold travels separately in <see cref="MailContent.Gold"/>.</summary>
public sealed record MailAttachment(string ItemCode, string ItemName, int Quantity)
{
    public void Write(PacketWriter w)
    {
        w.WriteString(ItemCode);
        w.WriteString(ItemName);
        w.WriteInt32(Quantity);
    }

    public static MailAttachment Read(PacketReader r) => new(r.ReadString(), r.ReadString(), r.ReadInt32());
}

/// <summary>
/// S→C: the body of one mail, after marking it read. Sent right after MailResult(128) as the
/// answer to MailRead(38), so a client that only knows 128 still works.
/// </summary>
public sealed record MailContent(long MailId, string Subject, string SentBy, long SentAtUnixMs, string Body,
    long Gold, IReadOnlyList<MailAttachment> Attachments, bool IsClaimed)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteInt64(MailId);
        w.WriteString(Subject);
        w.WriteString(SentBy);
        w.WriteInt64(SentAtUnixMs);
        w.WriteString(Body);
        w.WriteInt64(Gold);
        w.WriteInt32(Attachments.Count);
        foreach (var attachment in Attachments)
        {
            attachment.Write(w);
        }

        w.WriteBool(IsClaimed);
        return w.ToArray();
    }

    public static MailContent Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        var mailId = r.ReadInt64();
        var subject = r.ReadString();
        var sentBy = r.ReadString();
        var sentAt = r.ReadInt64();
        var text = r.ReadString();
        var gold = r.ReadInt64();
        var count = r.ReadInt32();
        if (count < 0 || count > 32)
        {
            throw new ProtocolException("mail attachment count out of range");
        }

        var attachments = new List<MailAttachment>(count);
        for (var i = 0; i < count; i++)
        {
            attachments.Add(MailAttachment.Read(r));
        }

        return new MailContent(mailId, subject, sentBy, sentAt, text, gold, attachments, r.ReadBool());
    }
}

public sealed record MailIdRequest(long MailId)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteInt64(MailId);
        return w.ToArray();
    }

    public static MailIdRequest Parse(ReadOnlySpan<byte> body) => new(new PacketReader(body).ReadInt64());
}

public sealed record MailSendRequest(string ToName, string Subject, string Body, string ItemCode, int Quantity, long Gold)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteString(ToName);
        w.WriteString(Subject);
        w.WriteString(Body);
        w.WriteString(ItemCode);
        w.WriteInt32(Quantity);
        w.WriteInt64(Gold);
        return w.ToArray();
    }

    public static MailSendRequest Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new MailSendRequest(r.ReadString(), r.ReadString(), r.ReadString(), r.ReadString(), r.ReadInt32(), r.ReadInt64());
    }
}

public sealed record MailResult(bool Success, ErrorCode Code, string Message, long MailId, long Gold, string ItemCode, int Quantity)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteBool(Success);
        w.WriteUInt16((ushort)Code);
        w.WriteString(Message);
        w.WriteInt64(MailId);
        w.WriteInt64(Gold);
        w.WriteString(ItemCode);
        w.WriteInt32(Quantity);
        return w.ToArray();
    }

    public static MailResult Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new MailResult(r.ReadBool(), (ErrorCode)r.ReadUInt16(), r.ReadString(), r.ReadInt64(), r.ReadInt64(), r.ReadString(), r.ReadInt32());
    }
}

// ------------------------------------------------------------------ trade

public sealed record TradeItem(long EntryId, string ItemCode, string Name, int Quantity, int EnhanceLevel)
{
    public void Write(PacketWriter w)
    {
        w.WriteInt64(EntryId);
        w.WriteString(ItemCode);
        w.WriteString(Name);
        w.WriteInt32(Quantity);
        w.WriteInt32(EnhanceLevel);
    }

    public static TradeItem Read(PacketReader r) =>
        new(r.ReadInt64(), r.ReadString(), r.ReadString(), r.ReadInt32(), r.ReadInt32());
}

public sealed record TradeRequestRequest(string TargetName)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteString(TargetName);
        return w.ToArray();
    }

    public static TradeRequestRequest Parse(ReadOnlySpan<byte> body) => new(new PacketReader(body).ReadString());
}

public sealed record TradeRespondRequest(bool Accept)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteBool(Accept);
        return w.ToArray();
    }

    public static TradeRespondRequest Parse(ReadOnlySpan<byte> body) => new(new PacketReader(body).ReadBool());
}

/// <summary>C→S: replace my side of the trade window. Confirmation resets on change.</summary>
public sealed record TradeOfferRequest(long Gold, IReadOnlyList<TradeItem> Items)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteInt64(Gold);
        w.WriteInt32(Items.Count);
        foreach (var item in Items)
        {
            item.Write(w);
        }

        return w.ToArray();
    }

    public static TradeOfferRequest Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        var gold = r.ReadInt64();
        var count = r.ReadInt32();
        if (count < 0 || count > 10)
        {
            throw new ProtocolException("trade item count out of range");
        }

        var items = new List<TradeItem>(count);
        for (var i = 0; i < count; i++)
        {
            items.Add(TradeItem.Read(r));
        }

        return new TradeOfferRequest(gold, items);
    }
}

public sealed record TradeConfirmRequest(bool Confirm)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteBool(Confirm);
        return w.ToArray();
    }

    public static TradeConfirmRequest Parse(ReadOnlySpan<byte> body) => new(new PacketReader(body).ReadBool());
}

/// <summary>S→C: the whole trade window state, from the receiver's point of view.</summary>
public sealed record TradeStateResponse(
    bool Active,
    int PartnerEntityId,
    string PartnerName,
    long MyGold,
    long PartnerGold,
    bool MyConfirmed,
    bool PartnerConfirmed,
    IReadOnlyList<TradeItem> MyItems,
    IReadOnlyList<TradeItem> PartnerItems)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteBool(Active);
        w.WriteInt32(PartnerEntityId);
        w.WriteString(PartnerName);
        w.WriteInt64(MyGold);
        w.WriteInt64(PartnerGold);
        w.WriteBool(MyConfirmed);
        w.WriteBool(PartnerConfirmed);
        WriteItems(w, MyItems);
        WriteItems(w, PartnerItems);
        return w.ToArray();
    }

    private static void WriteItems(PacketWriter w, IReadOnlyList<TradeItem> items)
    {
        w.WriteInt32(items.Count);
        foreach (var item in items)
        {
            item.Write(w);
        }
    }

    public static TradeStateResponse Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        var active = r.ReadBool();
        var partnerEntity = r.ReadInt32();
        var partnerName = r.ReadString();
        var myGold = r.ReadInt64();
        var partnerGold = r.ReadInt64();
        var myConfirmed = r.ReadBool();
        var partnerConfirmed = r.ReadBool();
        return new TradeStateResponse(active, partnerEntity, partnerName, myGold, partnerGold,
            myConfirmed, partnerConfirmed, ReadItems(r), ReadItems(r));
    }

    private static List<TradeItem> ReadItems(PacketReader r)
    {
        var count = r.ReadInt32();
        if (count < 0 || count > 10)
        {
            throw new ProtocolException("trade item count out of range");
        }

        var list = new List<TradeItem>(count);
        for (var i = 0; i < count; i++)
        {
            list.Add(TradeItem.Read(r));
        }

        return list;
    }
}

public sealed record TradeResult(bool Success, ErrorCode Code, string Message)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteBool(Success);
        w.WriteUInt16((ushort)Code);
        w.WriteString(Message);
        return w.ToArray();
    }

    public static TradeResult Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new TradeResult(r.ReadBool(), (ErrorCode)r.ReadUInt16(), r.ReadString());
    }
}

// ------------------------------------------------------------------ shop / npc

public sealed record ShopItem(string ItemCode, string Name, int Price, int BuyPrice, int RequiredLevel)
{
    public void Write(PacketWriter w)
    {
        w.WriteString(ItemCode);
        w.WriteString(Name);
        w.WriteInt32(Price);
        w.WriteInt32(BuyPrice);
        w.WriteInt32(RequiredLevel);
    }

    public static ShopItem Read(PacketReader r) =>
        new(r.ReadString(), r.ReadString(), r.ReadInt32(), r.ReadInt32(), r.ReadInt32());
}

public sealed record ShopListResponse(ErrorCode Code, int ShopId, string Title, IReadOnlyList<ShopItem> Items)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteUInt16((ushort)Code);
        w.WriteInt32(ShopId);
        w.WriteString(Title);
        w.WriteInt32(Items.Count);
        foreach (var item in Items)
        {
            item.Write(w);
        }

        return w.ToArray();
    }

    public static ShopListResponse Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        var code = (ErrorCode)r.ReadUInt16();
        var shopId = r.ReadInt32();
        var title = r.ReadString();
        var count = r.ReadInt32();
        if (count < 0 || count > 100)
        {
            throw new ProtocolException("shop size out of range");
        }

        var items = new List<ShopItem>(count);
        for (var i = 0; i < count; i++)
        {
            items.Add(ShopItem.Read(r));
        }

        return new ShopListResponse(code, shopId, title, items);
    }
}

/// <summary>
/// C→S: one shop's stock. The body is only the shop id (4 bytes); an empty body means shop 1,
/// which is what clients that send nothing have always got. Extra bytes after the id are ignored
/// so a ShopBuyRequest shaped body still parses to its shop id.
/// </summary>
public sealed record ShopListRequest(int ShopId)
{
    public const int DefaultShopId = 1;

    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteInt32(ShopId);
        return w.ToArray();
    }

    public static ShopListRequest Parse(ReadOnlySpan<byte> body)
    {
        if (body.Length == 0)
        {
            return new ShopListRequest(DefaultShopId);
        }

        if (body.Length < 4)
        {
            throw new ProtocolException($"shop list body of {body.Length} bytes is neither empty nor a 4 byte shopId");
        }

        return new ShopListRequest(new PacketReader(body).ReadInt32());
    }
}

public sealed record ShopBuyRequest(int ShopId, string ItemCode, int Count)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteInt32(ShopId);
        w.WriteString(ItemCode);
        w.WriteInt32(Count);
        return w.ToArray();
    }

    public static ShopBuyRequest Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new ShopBuyRequest(r.ReadInt32(), r.ReadString(), r.ReadInt32());
    }
}

public sealed record ShopSellRequest(long EntryId, int Count)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteInt64(EntryId);
        w.WriteInt32(Count);
        return w.ToArray();
    }

    public static ShopSellRequest Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new ShopSellRequest(r.ReadInt64(), r.ReadInt32());
    }
}

public sealed record ShopResult(bool Success, ErrorCode Code, string Message, long Gold, string ItemCode, int Quantity)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteBool(Success);
        w.WriteUInt16((ushort)Code);
        w.WriteString(Message);
        w.WriteInt64(Gold);
        w.WriteString(ItemCode);
        w.WriteInt32(Quantity);
        return w.ToArray();
    }

    public static ShopResult Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new ShopResult(r.ReadBool(), (ErrorCode)r.ReadUInt16(), r.ReadString(), r.ReadInt64(), r.ReadString(), r.ReadInt32());
    }
}

public sealed record NpcTalkRequest(int NpcId)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteInt32(NpcId);
        return w.ToArray();
    }

    public static NpcTalkRequest Parse(ReadOnlySpan<byte> body) => new(new PacketReader(body).ReadInt32());
}

/// <summary>S→C: what an NPC says, with the menu entries the client should show.</summary>
public sealed record NpcDialog(
    int NpcId,
    string Name,
    string Greeting,
    int ShopId,
    int QuestId,
    IReadOnlyList<string> Options)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteInt32(NpcId);
        w.WriteString(Name);
        w.WriteString(Greeting);
        w.WriteInt32(ShopId);
        w.WriteInt32(QuestId);
        w.WriteInt32(Options.Count);
        foreach (var option in Options)
        {
            w.WriteString(option);
        }

        return w.ToArray();
    }

    public static NpcDialog Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        var npcId = r.ReadInt32();
        var name = r.ReadString();
        var greeting = r.ReadString();
        var shopId = r.ReadInt32();
        var questId = r.ReadInt32();
        var count = r.ReadInt32();
        if (count < 0 || count > 16)
        {
            throw new ProtocolException("npc option count out of range");
        }

        var options = new List<string>(count);
        for (var i = 0; i < count; i++)
        {
            options.Add(r.ReadString());
        }

        return new NpcDialog(npcId, name, greeting, shopId, questId, options);
    }
}

/// <summary>S→C: someone wants to trade with you. Reply with <see cref="TradeRespondRequest"/>.</summary>
public sealed record TradeInviteNotice(string FromName, int ExpiresInSeconds)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteString(FromName);
        w.WriteInt32(ExpiresInSeconds);
        return w.ToArray();
    }

    public static TradeInviteNotice Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new TradeInviteNotice(r.ReadString(), r.ReadInt32());
    }
}
