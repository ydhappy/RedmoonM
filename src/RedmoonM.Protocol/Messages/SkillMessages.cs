namespace RedmoonM.Protocol.Messages;

/// <summary>Skill categories from the seed design (skills.json kind values).</summary>
public static class SkillKinds
{
    public const byte Attack = 0;
    public const byte Aoe = 1;
    public const byte Heal = 2;
    public const byte Buff = 3;
    public const byte Debuff = 4;
    public const byte Ultimate = 5;

    public static byte FromName(string? kind) => kind switch
    {
        "attack" => Attack,
        "aoe" => Aoe,
        "heal" => Heal,
        "buff" => Buff,
        "debuff" => Debuff,
        "ultimate" => Ultimate,
        _ => Attack,
    };

    public static string ToName(byte kind) => kind switch
    {
        Attack => "attack",
        Aoe => "aoe",
        Heal => "heal",
        Buff => "buff",
        Debuff => "debuff",
        Ultimate => "ultimate",
        _ => "attack",
    };
}

/// <summary>One skill as listed to a character, including why it cannot be learned yet.</summary>
public sealed record SkillInfo(
    string SkillId,
    string Name,
    byte Kind,
    string Alignment,
    int UnlockLevel,
    int MpCost,
    int CooldownSeconds,
    double Coefficient,
    int RequiredSpirit,
    int RequiredHonor,
    bool Learned)
{
    public void Write(PacketWriter w)
    {
        w.WriteString(SkillId);
        w.WriteString(Name);
        w.WriteByte(Kind);
        w.WriteString(Alignment);
        w.WriteInt32(UnlockLevel);
        w.WriteInt32(MpCost);
        w.WriteInt32(CooldownSeconds);
        w.WriteInt32((int)Math.Round(Coefficient * 100));
        w.WriteInt32(RequiredSpirit);
        w.WriteInt32(RequiredHonor);
        w.WriteBool(Learned);
    }

    public static SkillInfo Read(PacketReader r) => new(
        r.ReadString(),
        r.ReadString(),
        r.ReadByte(),
        r.ReadString(),
        r.ReadInt32(),
        r.ReadInt32(),
        r.ReadInt32(),
        r.ReadInt32() / 100.0,
        r.ReadInt32(),
        r.ReadInt32(),
        r.ReadBool());
}

/// <summary>S→C: every skill of the character's class, flagged as learned or not.</summary>
public sealed record SkillListResponse(ErrorCode Code, int Spirit, int Honor, IReadOnlyList<SkillInfo> Skills)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteUInt16((ushort)Code);
        w.WriteInt32(Spirit);
        w.WriteInt32(Honor);
        w.WriteInt32(Skills.Count);
        foreach (var skill in Skills)
        {
            skill.Write(w);
        }

        return w.ToArray();
    }

    public static SkillListResponse Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        var code = (ErrorCode)r.ReadUInt16();
        var spirit = r.ReadInt32();
        var honor = r.ReadInt32();
        var count = r.ReadInt32();
        if (count < 0 || count > 200)
        {
            throw new ProtocolException("skill list size out of range");
        }

        var list = new List<SkillInfo>(count);
        for (var i = 0; i < count; i++)
        {
            list.Add(SkillInfo.Read(r));
        }

        return new SkillListResponse(code, spirit, honor, list);
    }
}

/// <summary>C→S: learn a skill by id.</summary>
public sealed record SkillLearnRequest(string SkillId)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteString(SkillId);
        return w.ToArray();
    }

    public static SkillLearnRequest Parse(ReadOnlySpan<byte> body) => new(new PacketReader(body).ReadString());
}

/// <summary>S→C: learning outcome.</summary>
public sealed record SkillLearnResult(bool Success, ErrorCode Code, string Message, string SkillId, int SkillLevel)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteBool(Success);
        w.WriteUInt16((ushort)Code);
        w.WriteString(Message);
        w.WriteString(SkillId);
        w.WriteInt32(SkillLevel);
        return w.ToArray();
    }

    public static SkillLearnResult Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new SkillLearnResult(r.ReadBool(), (ErrorCode)r.ReadUInt16(), r.ReadString(), r.ReadString(), r.ReadInt32());
    }
}

/// <summary>C→S: cast a skill on an entity (single target) or a tile (area skills).</summary>
public sealed record SkillCastRequest(string SkillId, int TargetEntityId, int TargetX, int TargetY, ushort Sequence)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteString(SkillId);
        w.WriteInt32(TargetEntityId);
        w.WriteInt32(TargetX);
        w.WriteInt32(TargetY);
        w.WriteUInt16(Sequence);
        return w.ToArray();
    }

    public static SkillCastRequest Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new SkillCastRequest(r.ReadString(), r.ReadInt32(), r.ReadInt32(), r.ReadInt32(), r.ReadUInt16());
    }
}

/// <summary>S→C: casting outcome. <see cref="CooldownMs"/> lets the client draw the timer.</summary>
public sealed record SkillCastResult(
    bool Success,
    ErrorCode Code,
    string Message,
    string SkillId,
    int Damage,
    bool Critical,
    int TargetsHit,
    int MpLeft,
    int CooldownMs)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteBool(Success);
        w.WriteUInt16((ushort)Code);
        w.WriteString(Message);
        w.WriteString(SkillId);
        w.WriteInt32(Damage);
        w.WriteBool(Critical);
        w.WriteInt32(TargetsHit);
        w.WriteInt32(MpLeft);
        w.WriteInt32(CooldownMs);
        return w.ToArray();
    }

    public static SkillCastResult Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        return new SkillCastResult(r.ReadBool(), (ErrorCode)r.ReadUInt16(), r.ReadString(), r.ReadString(),
            r.ReadInt32(), r.ReadBool(), r.ReadInt32(), r.ReadInt32(), r.ReadInt32());
    }
}

/// <summary>One active buff/debuff as the client shows it.</summary>
public sealed record EffectInfo(
    int EffectId,
    string Name,
    bool IsDebuff,
    int RemainingMs,
    int TicksLeft,
    int AttackDelta,
    int DefenseDelta,
    int HpPerTick,
    int MoveDelta)
{
    public void Write(PacketWriter w)
    {
        w.WriteInt32(EffectId);
        w.WriteString(Name);
        w.WriteBool(IsDebuff);
        w.WriteInt32(RemainingMs);
        w.WriteInt32(TicksLeft);
        w.WriteInt32(AttackDelta);
        w.WriteInt32(DefenseDelta);
        w.WriteInt32(HpPerTick);
        w.WriteInt32(MoveDelta);
    }

    public static EffectInfo Read(PacketReader r) => new(
        r.ReadInt32(),
        r.ReadString(),
        r.ReadBool(),
        r.ReadInt32(),
        r.ReadInt32(),
        r.ReadInt32(),
        r.ReadInt32(),
        r.ReadInt32(),
        r.ReadInt32());
}

/// <summary>S→C: the full list of effects currently on the character (sent on any change).</summary>
public sealed record EffectsUpdate(IReadOnlyList<EffectInfo> Effects)
{
    public byte[] Encode()
    {
        var w = new PacketWriter();
        w.WriteInt32(Effects.Count);
        foreach (var effect in Effects)
        {
            effect.Write(w);
        }

        return w.ToArray();
    }

    public static EffectsUpdate Parse(ReadOnlySpan<byte> body)
    {
        var r = new PacketReader(body);
        var count = r.ReadInt32();
        if (count < 0 || count > 32)
        {
            throw new ProtocolException("effect count out of range");
        }

        var list = new List<EffectInfo>(count);
        for (var i = 0; i < count; i++)
        {
            list.Add(EffectInfo.Read(r));
        }

        return new EffectsUpdate(list);
    }
}
