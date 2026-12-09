package m.eldarn.client.protocol

/**
 * 메시지 본문 인코더/디코더.
 * 필드 순서는 src/Eldarn.Protocol/Messages.cs, Messages/InventoryMessages.cs 의
 * Write/Read 순서를 그대로 따른다(추측 금지).
 */

// ---------------------------------------------------------------- 서버 → 클라이언트

class LoginResultMsg(
    val success: Boolean,
    val code: Int,
    val message: String,
    val sessionToken: String,
    val accountName: String,
    val characterCount: Int,
    val accountCreated: Boolean,
) {
    companion object {
        fun parse(body: ByteArray): LoginResultMsg {
            val r = PacketReader(body)
            return LoginResultMsg(
                success = r.readBool(),
                code = r.readUInt16(),
                message = r.readString(),
                sessionToken = r.readString(),
                accountName = r.readString(),
                characterCount = r.readInt32(),
                accountCreated = r.readBool(),
            )
        }
    }
}

class CharacterSummary(
    val id: Long,
    val name: String,
    val characterClass: Int,
    val level: Int,
    val exp: Int,
    val hp: Int,
    val maxHp: Int,
    val gold: Long,
    val mapId: Int,
    val guild: String,
) {
    companion object {
        fun read(r: PacketReader) = CharacterSummary(
            id = r.readInt64(),
            name = r.readString(),
            characterClass = r.readByte(),
            level = r.readInt32(),
            exp = r.readInt32(),
            hp = r.readInt32(),
            maxHp = r.readInt32(),
            gold = r.readInt64(),
            mapId = r.readInt32(),
            guild = r.readString(),
        )
    }
}

class CharacterListMsg(
    val code: Int,
    val notice: String,
    val characters: List<CharacterSummary>,
) {
    companion object {
        fun parse(body: ByteArray): CharacterListMsg {
            val r = PacketReader(body)
            val code = r.readUInt16()
            val notice = r.readString()
            val count = r.readInt32()
            if (count < 0 || count > 64) throw ProtocolException("캐릭터 수가 이상합니다: $count")
            val list = ArrayList<CharacterSummary>(count)
            repeat(count) { list.add(CharacterSummary.read(r)) }
            return CharacterListMsg(code, notice, list)
        }
    }
}

class EnterWorldMsg(
    val success: Boolean,
    val code: Int,
    val message: String,
    val entityId: Int,
    val characterId: Long,
    val name: String,
    val characterClass: Int,
    val level: Int,
    val exp: Int,
    val hp: Int,
    val maxHp: Int,
    val mp: Int,
    val maxMp: Int,
    val gold: Long,
    val mapId: Int,
    val channel: Int,
    val x: Int,
    val y: Int,
) {
    companion object {
        fun parse(body: ByteArray): EnterWorldMsg {
            val r = PacketReader(body)
            return EnterWorldMsg(
                success = r.readBool(),
                code = r.readUInt16(),
                message = r.readString(),
                entityId = r.readInt32(),
                characterId = r.readInt64(),
                name = r.readString(),
                characterClass = r.readByte(),
                level = r.readInt32(),
                exp = r.readInt32(),
                hp = r.readInt32(),
                maxHp = r.readInt32(),
                mp = r.readInt32(),
                maxMp = r.readInt32(),
                gold = r.readInt64(),
                mapId = r.readInt32(),
                channel = r.readInt32(),
                x = r.readInt32(),
                y = r.readInt32(),
            )
        }
    }
}

/** 스냅샷 안의 엔티티 하나. kind 0=플레이어, 1=몬스터. */
class EntitySnapshotMsg(
    val entityId: Int,
    val kind: Int,
    val name: String,
    val x: Int,
    val y: Int,
    val hp: Int,
    val maxHp: Int,
    val level: Int,
) {
    companion object {
        const val KIND_PLAYER = 0
        const val KIND_MONSTER = 1

        fun read(r: PacketReader) = EntitySnapshotMsg(
            entityId = r.readInt32(),
            kind = r.readByte(),
            name = r.readString(),
            x = r.readInt32(),
            y = r.readInt32(),
            hp = r.readInt32(),
            maxHp = r.readInt32(),
            level = r.readInt32(),
        )
    }
}

class WorldSnapshotMsg(
    val tick: Int,
    val serverTimeMs: Long,
    val selfEntityId: Int,
    val hp: Int,
    val maxHp: Int,
    val mp: Int,
    val maxMp: Int,
    val exp: Int,
    val level: Int,
    val gold: Long,
    val x: Int,
    val y: Int,
    val mapId: Int,
    val channel: Int,
    val onlineInChannel: Int,
    val entities: List<EntitySnapshotMsg>,
    val events: List<String>,
) {
    companion object {
        fun parse(body: ByteArray): WorldSnapshotMsg {
            val r = PacketReader(body)
            val tick = r.readInt32()
            val serverTimeMs = r.readInt64()
            val selfEntityId = r.readInt32()
            val hp = r.readInt32()
            val maxHp = r.readInt32()
            val mp = r.readInt32()
            val maxMp = r.readInt32()
            val exp = r.readInt32()
            val level = r.readInt32()
            val gold = r.readInt64()
            val x = r.readInt32()
            val y = r.readInt32()
            val mapId = r.readInt32()
            val channel = r.readInt32()
            val onlineInChannel = r.readInt32()
            val entityCount = r.readInt32()
            if (entityCount < 0 || entityCount > 256) throw ProtocolException("엔티티 수가 이상합니다: $entityCount")
            val entities = ArrayList<EntitySnapshotMsg>(entityCount)
            repeat(entityCount) { entities.add(EntitySnapshotMsg.read(r)) }
            val eventCount = r.readInt32()
            if (eventCount < 0 || eventCount > 64) throw ProtocolException("이벤트 수가 이상합니다: $eventCount")
            val events = ArrayList<String>(eventCount)
            repeat(eventCount) { events.add(r.readString()) }
            return WorldSnapshotMsg(
                tick, serverTimeMs, selfEntityId, hp, maxHp, mp, maxMp, exp, level, gold,
                x, y, mapId, channel, onlineInChannel, entities, events,
            )
        }
    }
}

/** 관심 영역에 새로 들어온 엔티티(153). 첫 진입이면 전부 실려 온다. */
class EntityEnterMsg(val entities: List<EntitySnapshotMsg>) {
    companion object {
        fun parse(body: ByteArray): EntityEnterMsg {
            val r = PacketReader(body)
            val count = r.readInt32()
            if (count < 0 || count > 256) throw ProtocolException("엔티티 수가 이상합니다: $count")
            val list = ArrayList<EntitySnapshotMsg>(count)
            repeat(count) { list.add(EntitySnapshotMsg.read(r)) }
            return EntityEnterMsg(list)
        }
    }
}

/** 관심 영역에서 빠진 엔티티(154). */
class EntityLeaveMsg(val ids: List<Int>) {
    companion object {
        fun parse(body: ByteArray): EntityLeaveMsg {
            val r = PacketReader(body)
            val count = r.readInt32()
            if (count < 0 || count > 256) throw ProtocolException("이탈 수가 이상합니다: $count")
            val list = ArrayList<Int>(count)
            repeat(count) { list.add(r.readInt32()) }
            return EntityLeaveMsg(list)
        }
    }
}

/**
 * 전투 이벤트(140) — 기본 공격·몬스터 타격·스킬 피해의 확정 결과.
 * damageKind: 0 물리 · 1 마법 · 2 광역 · 3 보스 · 4 기타.
 * damage 0 + !critical + !killed 이면 회피(MISS)다(PvP 한정, 몬스터는 항상 맞는다).
 */
class CombatEventMsg(
    val attackerEntityId: Int,
    val targetEntityId: Int,
    val damage: Int,
    val critical: Boolean,
    val killed: Boolean,
    val damageKind: Int,
    val skillId: String,
    val targetHpLeft: Int,
) {
    companion object {
        const val KIND_PHYSICAL = 0
        const val KIND_MAGIC = 1
        const val KIND_AOE = 2
        const val KIND_BOSS = 3
        const val KIND_OTHER = 4

        fun parse(body: ByteArray): CombatEventMsg {
            val r = PacketReader(body)
            return CombatEventMsg(
                attackerEntityId = r.readInt32(),
                targetEntityId = r.readInt32(),
                damage = r.readInt32(),
                critical = r.readBool(),
                killed = r.readBool(),
                damageKind = r.readByte(),
                skillId = r.readString(),
                targetHpLeft = r.readInt32(),
            )
        }
    }
}

/** 사망 통보(141) — 쓰러진 본인에게만 온다. respawnSeconds 뒤 서버가 자동 부활시킨다. */
class DeathNoticeMsg(
    val killerName: String,
    val message: String,
    val penaltyExp: Int,
    val respawnSeconds: Int,
    val honorChange: Int,
) {
    companion object {
        fun parse(body: ByteArray): DeathNoticeMsg {
            val r = PacketReader(body)
            return DeathNoticeMsg(
                killerName = r.readString(),
                message = r.readString(),
                penaltyExp = r.readInt32(),
                respawnSeconds = r.readInt32(),
                honorChange = r.readInt32(),
            )
        }
    }
}

/** 능력치 갱신(142) — 부활·장비 변경 뒤 HP/MP 확정치. */
class StatUpdateMsg(
    val str: Int,
    val spr: Int,
    val dex: Int,
    val pow: Int,
    val statPoints: Int,
    val honor: Int,
    val attackPhysical: Int,
    val attackMagic: Int,
    val defense: Int,
    val accuracy: Int,
    val evasion: Int,
    val hp: Int,
    val maxHp: Int,
    val mp: Int,
    val maxMp: Int,
) {
    companion object {
        fun parse(body: ByteArray): StatUpdateMsg {
            val r = PacketReader(body)
            return StatUpdateMsg(
                str = r.readInt32(),
                spr = r.readInt32(),
                dex = r.readInt32(),
                pow = r.readInt32(),
                statPoints = r.readInt32(),
                honor = r.readInt32(),
                attackPhysical = r.readInt32(),
                attackMagic = r.readInt32(),
                defense = r.readInt32(),
                accuracy = r.readInt32(),
                evasion = r.readInt32(),
                hp = r.readInt32(),
                maxHp = r.readInt32(),
                mp = r.readInt32(),
                maxMp = r.readInt32(),
            )
        }
    }
}

/** 스킬 시전 결과(119) — 정본 22 `SkillCast` 응답. */
class SkillCastResultMsg(
    val success: Boolean,
    val code: Int,
    val message: String,
    val skillId: String,
    val damage: Int,
    val critical: Boolean,
    val targetsHit: Int,
    val mpLeft: Int,
    val cooldownMs: Int,
) {
    companion object {
        fun parse(body: ByteArray): SkillCastResultMsg {
            val r = PacketReader(body)
            return SkillCastResultMsg(
                success = r.readBool(),
                code = r.readUInt16(),
                message = r.readString(),
                skillId = r.readString(),
                damage = r.readInt32(),
                critical = r.readBool(),
                targetsHit = r.readInt32(),
                mpLeft = r.readInt32(),
                cooldownMs = r.readInt32(),
            )
        }
    }
}

/** MVP 스킬이 맞춘 대상 하나(149 안). */
class MvpEffectTargetMsg(
    val entityId: Int,
    val damage: Int,
    val hpLeft: Int,
    val killed: Boolean,
    val critical: Boolean,
)

/**
 * MVP 스킬 결과(149) — 정본 68 `MvpUseSkill` 응답. MVP 프로필의 실제 스킬 경로다.
 * 회복 스킬의 `damage` 는 회복량이다.
 */
class MvpEffectMsg(
    val skillId: Int,
    val code: String,
    val x: Int,
    val y: Int,
    val mpLeft: Int,
    val cooldownMs: Int,
    val targets: List<MvpEffectTargetMsg>,
) {
    companion object {
        fun parse(body: ByteArray): MvpEffectMsg {
            val r = PacketReader(body)
            val skillId = r.readInt32()
            val code = r.readString()
            val x = r.readInt32()
            val y = r.readInt32()
            val mpLeft = r.readInt32()
            val cooldownMs = r.readInt32()
            val count = r.readInt32()
            if (count < 0 || count > 32) throw ProtocolException("스킬 대상 수가 이상합니다: $count")
            val targets = ArrayList<MvpEffectTargetMsg>(count)
            repeat(count) {
                targets.add(
                    MvpEffectTargetMsg(
                        entityId = r.readInt32(),
                        damage = r.readInt32(),
                        hpLeft = r.readInt32(),
                        killed = r.readBool(),
                        critical = r.readBool(),
                    )
                )
            }
            return MvpEffectMsg(skillId, code, x, y, mpLeft, cooldownMs, targets)
        }
    }
}

/** 우편 결과(128) — 읽음·수령·삭제 응답. */
class MailResultMsg(
    val success: Boolean,
    val code: Int,
    val message: String,
    val mailId: Long,
    val gold: Long,
    val itemCode: String,
    val quantity: Int,
) {
    companion object {
        fun parse(body: ByteArray): MailResultMsg {
            val r = PacketReader(body)
            return MailResultMsg(
                success = r.readBool(),
                code = r.readUInt16(),
                message = r.readString(),
                mailId = r.readInt64(),
                gold = r.readInt64(),
                itemCode = r.readString(),
                quantity = r.readInt32(),
            )
        }
    }
}

/** 우편 첨부 하나. */
class MailAttachmentMsg(val itemCode: String, val itemName: String, val quantity: Int)

/**
 * 우편 본문(155). MailRead(38) 응답으로 MailResult(128) **뒤에** 이어 온다(정본 개정 85bf8d1).
 * 시각은 epoch ms UTC 다.
 */
class MailContentMsg(
    val mailId: Long,
    val subject: String,
    val sentBy: String,
    val sentAtUnixMs: Long,
    val body: String,
    val gold: Long,
    val attachments: List<MailAttachmentMsg>,
    val claimed: Boolean,
) {
    companion object {
        fun parse(body: ByteArray): MailContentMsg {
            val r = PacketReader(body)
            val mailId = r.readInt64()
            val subject = r.readString()
            val sentBy = r.readString()
            val sentAt = r.readInt64()
            val text = r.readString()
            val gold = r.readInt64()
            val count = r.readInt32()
            if (count < 0 || count > 10) throw ProtocolException("첨부 수가 이상합니다: $count")
            val attachments = ArrayList<MailAttachmentMsg>(count)
            repeat(count) {
                attachments.add(MailAttachmentMsg(r.readString(), r.readString(), r.readInt32()))
            }
            return MailContentMsg(mailId, subject, sentBy, sentAt, text, gold, attachments, r.readBool())
        }
    }
}

/** 포털·맵 전환 결과(145). */
class MapChangeResultMsg(
    val success: Boolean,
    val code: Int,
    val message: String,
    val mapId: Int,
    val mapName: String,
    val x: Int,
    val y: Int,
) {
    companion object {
        fun parse(body: ByteArray): MapChangeResultMsg {
            val r = PacketReader(body)
            return MapChangeResultMsg(
                success = r.readBool(),
                code = r.readUInt16(),
                message = r.readString(),
                mapId = r.readInt32(),
                mapName = r.readString(),
                x = r.readInt32(),
                y = r.readInt32(),
            )
        }
    }
}

/** scope 0=근거리, 1=채널, 2=시스템 */
class ChatBroadcastMsg(
    val scope: Int,
    val from: String,
    val text: String,
    val serverTimeMs: Long,
) {
    companion object {
        const val SCOPE_LOCAL = 0
        const val SCOPE_CHANNEL = 1
        const val SCOPE_SYSTEM = 2

        fun parse(body: ByteArray): ChatBroadcastMsg {
            val r = PacketReader(body)
            return ChatBroadcastMsg(r.readByte(), r.readString(), r.readString(), r.readInt64())
        }
    }
}

class ErrorResultMsg(val code: Int, val message: String, val relatedOpcode: Int) {
    companion object {
        fun parse(body: ByteArray): ErrorResultMsg {
            val r = PacketReader(body)
            return ErrorResultMsg(r.readUInt16(), r.readString(), r.readUInt16())
        }
    }
}

class PongMsg(val clientTimeMs: Long, val serverTimeMs: Long, val onlinePlayers: Int) {
    companion object {
        fun parse(body: ByteArray): PongMsg {
            val r = PacketReader(body)
            return PongMsg(r.readInt64(), r.readInt64(), r.readInt32())
        }
    }
}

class InventoryItemMsg(
    val entryId: Long,
    val itemCode: String,
    val name: String,
    val kind: Int,
    val equipSlot: String,
    val quantity: Int,
    val enhanceLevel: Int,
    val equipped: Boolean,
    val attack: Int,
    val defense: Int,
    val requiredLevel: Int,
    val sellPrice: Int,
) {
    companion object {
        fun read(r: PacketReader) = InventoryItemMsg(
            entryId = r.readInt64(),
            itemCode = r.readString(),
            name = r.readString(),
            kind = r.readByte(),
            equipSlot = r.readString(),
            quantity = r.readInt32(),
            enhanceLevel = r.readInt32(),
            equipped = r.readBool(),
            attack = r.readInt32(),
            defense = r.readInt32(),
            requiredLevel = r.readInt32(),
            sellPrice = r.readInt32(),
        )
    }
}

class InventoryListMsg(val code: Int, val gold: Long, val items: List<InventoryItemMsg>) {
    companion object {
        fun parse(body: ByteArray): InventoryListMsg {
            val r = PacketReader(body)
            val code = r.readUInt16()
            val gold = r.readInt64()
            val count = r.readInt32()
            if (count < 0 || count > 200) throw ProtocolException("소지품 수가 이상합니다: $count")
            val items = ArrayList<InventoryItemMsg>(count)
            repeat(count) { items.add(InventoryItemMsg.read(r)) }
            return InventoryListMsg(code, gold, items)
        }
    }
}

// ---------------------------------------------------------------- 클라이언트 → 서버

object ClientMessages {

    /** Login(account, password, resumeToken). resumeToken 은 없으면 "". */
    fun login(account: String, password: String, resumeToken: String = ""): ByteArray {
        val w = PacketWriter()
        w.writeString(account)
        w.writeString(password)
        w.writeString(resumeToken)
        return FrameCodec.encode(Op.LOGIN, w.toByteArray())
    }

    /** CreateCharacter(name, class). 이름이 비면 서버는 캐릭터 목록을 돌려준다. */
    fun createCharacter(name: String, characterClass: Int): ByteArray {
        val w = PacketWriter()
        w.writeString(name)
        w.writeByte(characterClass)
        return FrameCodec.encode(Op.CREATE_CHARACTER, w.toByteArray())
    }

    fun characterList(): ByteArray = createCharacter("", 0)

    fun enterWorld(characterId: Long, channel: Int = 0): ByteArray {
        val w = PacketWriter()
        w.writeInt64(characterId)
        w.writeInt32(channel)
        return FrameCodec.encode(Op.ENTER_WORLD, w.toByteArray())
    }

    fun move(x: Int, y: Int, sequence: Int): ByteArray {
        val w = PacketWriter()
        w.writeInt32(x)
        w.writeInt32(y)
        w.writeUInt16(sequence and 0xFFFF)
        return FrameCodec.encode(Op.MOVE, w.toByteArray())
    }

    fun attack(targetEntityId: Int, sequence: Int): ByteArray {
        val w = PacketWriter()
        w.writeInt32(targetEntityId)
        w.writeUInt16(sequence and 0xFFFF)
        return FrameCodec.encode(Op.ATTACK, w.toByteArray())
    }

    /**
     * MvpUseSkill(68){int32 skillId, int32 targetId(0 = 자기 자신)} — MVP 프로필의 주 스킬 경로.
     * 응답은 MvpEffect(149)다(대상별 피해·치명타·처치·남은 HP).
     */
    fun mvpUseSkill(skillId: Int, targetId: Int): ByteArray {
        val w = PacketWriter()
        w.writeInt32(skillId)
        w.writeInt32(targetId)
        return FrameCodec.encode(Op.MVP_USE_SKILL, w.toByteArray())
    }

    /**
     * SkillCast(22){string skillId, int32 targetEntityId, int32 targetX, int32 targetY, uint16 sequence} —
     * 정본 경로(습득한 스킬만). 응답은 SkillCastResult(119).
     */
    fun skillCast(skillId: String, targetEntityId: Int, targetX: Int, targetY: Int, sequence: Int): ByteArray {
        val w = PacketWriter()
        w.writeString(skillId)
        w.writeInt32(targetEntityId)
        w.writeInt32(targetX)
        w.writeInt32(targetY)
        w.writeUInt16(sequence and 0xFFFF)
        return FrameCodec.encode(Op.SKILL_CAST, w.toByteArray())
    }

    /** Respawn(60) — 빈 바디. */
    fun respawn(): ByteArray = FrameCodec.encode(Op.RESPAWN, ByteArray(0))

    /** ChatRequestEx(text, scope, target). target 은 귓속말(5)에서만 쓰고, 아니면 "". */
    fun chat(text: String, scope: Int, target: String = ""): ByteArray {
        val w = PacketWriter()
        w.writeString(text)
        w.writeByte(scope)
        w.writeString(target)
        return FrameCodec.encode(Op.CHAT, w.toByteArray())
    }

    fun ping(clientTimeMs: Long): ByteArray {
        val w = PacketWriter()
        w.writeInt64(clientTimeMs)
        return FrameCodec.encode(Op.PING, w.toByteArray())
    }

    fun inventoryList(characterId: Long): ByteArray {
        val w = PacketWriter()
        w.writeInt64(characterId)
        return FrameCodec.encode(Op.INVENTORY_LIST, w.toByteArray())
    }

    /** MailRead(38){mailId} — 응답 MailResult(128) 뒤에 MailContent(155)가 이어 온다. */
    fun mailRead(mailId: Long): ByteArray {
        val w = PacketWriter()
        w.writeInt64(mailId)
        return FrameCodec.encode(Op.MAIL_READ, w.toByteArray())
    }

    /**
     * ShopList(47){shopId} — 정본 개정으로 전용 파서(ShopListRequest)를 쓴다.
     * 바디는 shopId 4바이트뿐이고, 빈 바디면 서버가 shopId 1로 본다.
     */
    fun shopList(shopId: Int = 1): ByteArray {
        val w = PacketWriter()
        w.writeInt32(shopId)
        return FrameCodec.encode(Op.SHOP_LIST, w.toByteArray())
    }

    /** PartySettings(80){lootRule, shareRadius} — 파티장만. lootRule 은 "순차"·"자유". */
    fun partySettings(lootRule: String, shareRadius: Int): ByteArray {
        val w = PacketWriter()
        w.writeString(lootRule)
        w.writeInt32(shareRadius)
        return FrameCodec.encode(Op.PARTY_SETTINGS, w.toByteArray())
    }
}
