namespace RedmoonM.Protocol.Messages;

/// <summary>
/// MVP 슬라이스(docs/13 §4) 확정 메시지. 기존 0.2.0 메시지는 그대로 두고, MVP 클라이언트가
/// 쓰는 짧은 메시지만 여기에 따로 둔다. 모든 id 는 seed-mvp 의 숫자 id 를 그대로 쓴다
/// (아이템 1001~, 몬스터 5001~, NPC 7001~, 스킬 10001~).
/// </summary>
public static class MvpNpcKinds
{
    public const byte Shop = 0;
    public const byte Quest = 1;
    public const byte Talk = 2;

    public static byte FromCode(string? code) => code switch
    {
        "shop" => Shop,
        "quest" => Quest,
        _ => Talk,
    };

    public static string ToCode(byte kind) => kind switch
    {
        Shop => "shop",
        Quest => "quest",
        _ => "talk",
    };
}

/// <summary>퀘스트 상태 값(docs/13 MVP 확정분).</summary>
public static class MvpQuestStates
{
    public const byte Available = 0;
    public const byte Active = 1;
    public const byte Complete = 2;
    public const byte Rewarded = 3;
}

/// <summary>
/// MVP 오류 코드. 기존 <see cref="ErrorCode"/> 규격은 그대로 두고, 클라이언트가 화면에 그대로
/// 띄우는 짧은 코드(E..)를 따로 매핑한다(docs/13 §4).
/// </summary>
public static class MvpErrorCodes
{
    public const string Auth = "E1";
    public const string NameRule = "E7";
    public const string Cooldown = "E11";
    public const string TargetNotFound = "E17";
    public const string ClassMismatch = "E20";
    public const string NotEnoughGold = "E21";
    public const string InventoryFull = "E22";
    public const string NotEnoughMp = "E23";

    public static string Of(ErrorCode code) => code switch
    {
        ErrorCode.None => "E0",
        ErrorCode.InvalidCredentials => Auth,
        ErrorCode.InvalidCharacterName => NameRule,
        ErrorCode.OnCooldown => Cooldown,
        ErrorCode.TargetNotFound => TargetNotFound,
        ErrorCode.ClassMismatch => ClassMismatch,
        ErrorCode.NotEnoughGold => NotEnoughGold,
        ErrorCode.InventoryFull => InventoryFull,
        ErrorCode.NotEnoughMp => NotEnoughMp,
        _ => "E" + ((ushort)code),
    };

    /// <summary>"[E20] 다른 직업 전용 아이템입니다" 처럼 오류 코드를 메시지 앞에 붙인다.</summary>
    public static string Format(ErrorCode code, string message) => $"[{Of(code)}] {message}";
}

/// <summary>C→S interact{npcId}: NPC 와 대화(상점·퀘스트·잡담).</summary>
public sealed record MvpInteractRequest(int NpcId)
{
    public byte[] Encode()
    {
        var w = new PacketWriter(8);
        w.WriteInt32(NpcId);
        return w.ToArray();
    }

    public static MvpInteractRequest Parse(ReadOnlySpan<byte> body) => new(new PacketReader(body).ReadInt32());
}

/// <summary>
/// C→S shopBuy{itemId,count,requestId}: NPC 상점에서 산다. count 0 이면 1.
/// requestId 는 멱등성 키(SV-09)이며 필수다. 같은 키가 다시 오면 서버는 이전 결과를 그대로 돌려준다.
/// </summary>
public sealed record MvpShopBuyRequest(int ItemId, int Count, string RequestId = "")
{
    public byte[] Encode()
    {
        var w = new PacketWriter(32);
        w.WriteInt32(ItemId);
        w.WriteInt32(Count);
        w.WriteString(RequestId ?? string.Empty);
        return w.ToArray();
    }

    public static MvpShopBuyRequest Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        var itemId = r.ReadInt32();
        var count = r.Remaining >= 4 ? r.ReadInt32() : 1;
        var requestId = r.Remaining >= 2 ? r.ReadString() : string.Empty;
        return new MvpShopBuyRequest(itemId, count, requestId);
    }
}

/// <summary>
/// C→S shopSell{slot,count}: 소지품을 판다. slot 은 1부터 시작하는 소지품 위치이며
/// <see cref="MvpInventoryItem.Slot"/> 와 같은 값이다(서버 정렬 순서 = entry id 순).
/// </summary>
public sealed record MvpShopSellRequest(int Slot, int Count, string RequestId = "")
{
    public byte[] Encode()
    {
        var w = new PacketWriter(32);
        w.WriteInt32(Slot);
        w.WriteInt32(Count);
        w.WriteString(RequestId ?? string.Empty);
        return w.ToArray();
    }

    public static MvpShopSellRequest Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        var slot = r.ReadInt32();
        var count = r.Remaining >= 4 ? r.ReadInt32() : 1;
        var requestId = r.Remaining >= 2 ? r.ReadString() : string.Empty;
        return new MvpShopSellRequest(slot, count, requestId);
    }
}

/// <summary>C→S inventory{}: 소지품과 골드를 다시 받는다.</summary>
public sealed record MvpInventoryRequest
{
    public byte[] Encode() => Array.Empty<byte>();

    public static MvpInventoryRequest Parse(ReadOnlySpan<byte> body) => new();
}

/// <summary>C→S useSkill{skillId,targetId}: 대상에게 스킬을 쓴다(targetId 0 이면 자기 자신).</summary>
public sealed record MvpUseSkillRequest(int SkillId, int TargetId)
{
    public byte[] Encode()
    {
        var w = new PacketWriter(12);
        w.WriteInt32(SkillId);
        w.WriteInt32(TargetId);
        return w.ToArray();
    }

    public static MvpUseSkillRequest Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        var skillId = r.ReadInt32();
        var targetId = r.Remaining >= 4 ? r.ReadInt32() : 0;
        return new MvpUseSkillRequest(skillId, targetId);
    }
}

/// <summary>C→S questAccept{questId}: 퀘스트를 받는다.</summary>
public sealed record MvpQuestAcceptRequest(int QuestId)
{
    public byte[] Encode()
    {
        var w = new PacketWriter(8);
        w.WriteInt32(QuestId);
        return w.ToArray();
    }

    public static MvpQuestAcceptRequest Parse(ReadOnlySpan<byte> body) => new(new PacketReader(body).ReadInt32());
}

/// <summary>S→C npcDialog{npcId,kind,text,options[]}.</summary>
public sealed record MvpNpcDialogResponse(int NpcId, byte Kind, string Name, string Text, IReadOnlyList<string> Options)
{
    public byte[] Encode()
    {
        var w = new PacketWriter(96);
        w.WriteInt32(NpcId);
        w.WriteByte(Kind);
        w.WriteString(Name);
        w.WriteString(Text);
        w.WriteInt32(Options.Count);
        foreach (var option in Options)
        {
            w.WriteString(option);
        }

        return w.ToArray();
    }

    public static MvpNpcDialogResponse Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        var npcId = r.ReadInt32();
        var kind = r.ReadByte();
        var name = r.ReadString();
        var text = r.ReadString();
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

        return new MvpNpcDialogResponse(npcId, kind, name, text, options);
    }
}

/// <summary>상점 한 줄. 구매가는 <see cref="Price"/>, 판매가는 <see cref="SellPrice"/>.</summary>
public sealed record MvpShopItem(int ItemId, string Code, string Name, int Price, int SellPrice, int MaxStack)
{
    public void Write(PacketWriter w)
    {
        w.WriteInt32(ItemId);
        w.WriteString(Code);
        w.WriteString(Name);
        w.WriteInt32(Price);
        w.WriteInt32(SellPrice);
        w.WriteInt32(MaxStack);
    }

    public static MvpShopItem Read(PacketReader r) =>
        new(r.ReadInt32(), r.ReadString(), r.ReadString(), r.ReadInt32(), r.ReadInt32(), r.ReadInt32());
}

/// <summary>S→C shopList{items[]}.</summary>
public sealed record MvpShopListResponse(ErrorCode Code, int NpcId, string Title, IReadOnlyList<MvpShopItem> Items)
{
    public byte[] Encode()
    {
        var w = new PacketWriter(128);
        w.WriteUInt16((ushort)Code);
        w.WriteInt32(NpcId);
        w.WriteString(MvpErrorCodes.Of(Code));
        w.WriteString(Title);
        w.WriteInt32(Items.Count);
        foreach (var item in Items)
        {
            item.Write(w);
        }

        return w.ToArray();
    }

    public static MvpShopListResponse Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        var code = (ErrorCode)r.ReadUInt16();
        var npcId = r.ReadInt32();
        r.ReadString(); // code text
        var title = r.ReadString();
        var count = r.ReadInt32();
        if (count < 0 || count > 64)
        {
            throw new ProtocolException("shop list size out of range");
        }

        var items = new List<MvpShopItem>(count);
        for (var i = 0; i < count; i++)
        {
            items.Add(MvpShopItem.Read(r));
        }

        return new MvpShopListResponse(code, npcId, title, items);
    }
}

/// <summary>소지품 한 줄. Slot 은 1부터 시작하는 위치이며 shopSell 의 slot 과 같다.</summary>
public sealed record MvpInventoryItem(int Slot, int ItemId, string Code, string Name, int Quantity, bool Equipped, string EquipSlot, int SellPrice)
{
    public void Write(PacketWriter w)
    {
        w.WriteInt32(Slot);
        w.WriteInt32(ItemId);
        w.WriteString(Code);
        w.WriteString(Name);
        w.WriteInt32(Quantity);
        w.WriteBool(Equipped);
        w.WriteString(EquipSlot);
        w.WriteInt32(SellPrice);
    }

    public static MvpInventoryItem Read(PacketReader r) => new(
        r.ReadInt32(), r.ReadInt32(), r.ReadString(), r.ReadString(), r.ReadInt32(), r.ReadBool(), r.ReadString(), r.ReadInt32());
}

/// <summary>S→C inventory{items[],gold}.</summary>
public sealed record MvpInventoryResponse(ErrorCode Code, long Gold, IReadOnlyList<MvpInventoryItem> Items)
{
    public byte[] Encode()
    {
        var w = new PacketWriter(256);
        w.WriteUInt16((ushort)Code);
        w.WriteString(MvpErrorCodes.Of(Code));
        w.WriteInt64(Gold);
        w.WriteInt32(Items.Count);
        foreach (var item in Items)
        {
            item.Write(w);
        }

        return w.ToArray();
    }

    public static MvpInventoryResponse Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        var code = (ErrorCode)r.ReadUInt16();
        r.ReadString();
        var gold = r.ReadInt64();
        var count = r.ReadInt32();
        if (count < 0 || count > 128)
        {
            throw new ProtocolException("mvp inventory size out of range");
        }

        var items = new List<MvpInventoryItem>(count);
        for (var i = 0; i < count; i++)
        {
            items.Add(MvpInventoryItem.Read(r));
        }

        return new MvpInventoryResponse(code, gold, items);
    }
}

/// <summary>effect{skillId,x,y,targets[]} 의 대상 한 건.</summary>
public sealed record MvpEffectTarget(int EntityId, int Damage, int Hp, bool Killed, bool Critical)
{
    public void Write(PacketWriter w)
    {
        w.WriteInt32(EntityId);
        w.WriteInt32(Damage);
        w.WriteInt32(Hp);
        w.WriteBool(Killed);
        w.WriteBool(Critical);
    }

    public static MvpEffectTarget Read(PacketReader r) =>
        new(r.ReadInt32(), r.ReadInt32(), r.ReadInt32(), r.ReadBool(), r.ReadBool());
}

/// <summary>
/// S→C effect{skillId,x,y,targets[]}. 대상에게 적용된 결과와 이펙트 기준 좌표를 함께 보낸다.
/// </summary>
public sealed record MvpEffectResponse(int SkillId, string Code, int X, int Y, int MpLeft, int CooldownMs, IReadOnlyList<MvpEffectTarget> Targets)
{
    public byte[] Encode()
    {
        var w = new PacketWriter(128);
        w.WriteInt32(SkillId);
        w.WriteString(Code);
        w.WriteInt32(X);
        w.WriteInt32(Y);
        w.WriteInt32(MpLeft);
        w.WriteInt32(CooldownMs);
        w.WriteInt32(Targets.Count);
        foreach (var target in Targets)
        {
            target.Write(w);
        }

        return w.ToArray();
    }

    public static MvpEffectResponse Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        var skillId = r.ReadInt32();
        var code = r.ReadString();
        var x = r.ReadInt32();
        var y = r.ReadInt32();
        var mpLeft = r.ReadInt32();
        var cooldownMs = r.ReadInt32();
        var count = r.ReadInt32();
        if (count < 0 || count > 32)
        {
            throw new ProtocolException("effect target count out of range");
        }

        var targets = new List<MvpEffectTarget>(count);
        for (var i = 0; i < count; i++)
        {
            targets.Add(MvpEffectTarget.Read(r));
        }

        return new MvpEffectResponse(skillId, code, x, y, mpLeft, cooldownMs, targets);
    }
}

/// <summary>S→C questUpdate{questId,progress,goal,state}.</summary>
public sealed record MvpQuestUpdate(int QuestId, int Progress, int Goal, byte State, string Title)
{
    public byte[] Encode()
    {
        var w = new PacketWriter(64);
        w.WriteInt32(QuestId);
        w.WriteInt32(Progress);
        w.WriteInt32(Goal);
        w.WriteByte(State);
        w.WriteString(Title);
        return w.ToArray();
    }

    public static MvpQuestUpdate Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new MvpQuestUpdate(r.ReadInt32(), r.ReadInt32(), r.ReadInt32(), r.ReadByte(), r.ReadString());
    }
}
