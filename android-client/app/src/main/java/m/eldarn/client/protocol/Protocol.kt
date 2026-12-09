package m.eldarn.client.protocol

import java.io.ByteArrayOutputStream

/**
 * Eldarn 프로토콜 v1 (docs/03-프로토콜.md, src/Eldarn.Protocol 과 같은 규칙).
 *
 * 프레임: [uint32 길이(리틀엔디언)] [version:1] [opcode:uint16 리틀엔디언] [body]
 *  - "길이"는 version + opcode + body 의 바이트 수다(4바이트 프리픽스는 제외).
 *  - 문자열은 uint16 바이트 길이 + UTF-8.
 *  - 정수는 모두 리틀엔디언.
 */
object ProtocolConstants {
    const val VERSION: Byte = 1
    const val LENGTH_PREFIX_SIZE = 4
    const val HEADER_SIZE = 3
    const val MAX_PAYLOAD_SIZE = 4 * 1024
    const val MAX_STRING_LENGTH = 512

    /** 서버가 한 요청에 허용하는 이동 타일 수(체비셰프 거리). */
    const val MAX_MOVE_TILES = 8

    /** 공격 사거리(타일). */
    const val ATTACK_RANGE = 3
}

/** 오퍼코드. 값은 src/Eldarn.Protocol/Opcode.cs 와 같다. */
object Op {
    const val NONE = 0

    // 클라이언트 → 게임 서버
    const val LOGIN = 1
    const val CREATE_CHARACTER = 2
    const val ENTER_WORLD = 3
    const val MOVE = 4
    const val ATTACK = 5
    const val CHAT = 6
    const val PING = 7
    const val INVENTORY_LIST = 11

    /** 정본 14 — 소모품 사용(int64 entryId, int32 count). 응답 InventoryUpdate(112). */
    const val USE_ITEM = 14

    /** 정본 22 — 스킬 시전(문자열 skillId). 습득한 스킬만 받는다(레거시 경로). */
    const val SKILL_CAST = 22
    const val MAIL_READ = 38
    const val SHOP_LIST = 47

    /** 정본 60 — 부활 요청(빈 바디). */
    const val RESPAWN = 60

    /** 정본 64 — MVP NPC 상호작용(int npcId). 응답 MvpNpcDialog(146), 상점이면 MvpShopList(147)가 이어진다. */
    const val MVP_INTERACT = 64

    /** 정본 65 — MVP 상점 구매(int itemId, int count, string requestId(멱등 키)). 응답 MvpInventoryResult(148). */
    const val MVP_SHOP_BUY = 65

    /** 정본 66 — MVP 상점 판매(int slot(1부터), int count, string requestId). 응답 MvpInventoryResult(148). */
    const val MVP_SHOP_SELL = 66

    /** 정본 67 — MVP 소지품 조회(빈 바디). 응답 MvpInventoryResult(148). */
    const val MVP_INVENTORY = 67

    /** 정본 68 — MVP 스킬 사용(int skillId, int targetId(0=자기 자신)). MVP 프로필의 주 경로. */
    const val MVP_USE_SKILL = 68

    /** 정본 69 — MVP 퀘스트 수락(int questId). 응답 MvpQuestUpdate(152). */
    const val MVP_QUEST_ACCEPT = 69

    /** 파티 룻 규칙·공유 반경 변경(파티장만). 70~79는 로그인 서버 예약이라 80을 쓴다. */
    const val PARTY_SETTINGS = 80

    // 서버 → 클라이언트
    const val LOGIN_RESULT = 101
    const val CHARACTER_LIST = 102
    const val ENTER_WORLD_RESULT = 103
    const val WORLD_SNAPSHOT = 104
    const val CHAT_BROADCAST = 105
    const val ERROR_RESULT = 106
    const val PONG = 107
    const val INVENTORY_LIST_RESULT = 111

    /** 정본 112 — 소지품 갱신(uint16 code, string notice, int64 gold, items[]). UseItem(14) 응답. */
    const val INVENTORY_UPDATE = 112
    const val SKILL_CAST_RESULT = 119
    const val MAIL_RESULT = 128
    const val EFFECTS_UPDATE = 120
    const val COMBAT_EVENT = 140
    const val DEATH_NOTICE = 141
    const val STAT_UPDATE = 142
    const val MAP_CHANGE_RESULT = 145

    /** 정본 146 — MVP NPC 대화(int npcId, uint8 kind, string name, string text, options[]). */
    const val MVP_NPC_DIALOG = 146

    /** 정본 147 — MVP 상점 목록(uint16 code, int npcId, string codeText, string title, items[]). */
    const val MVP_SHOP_LIST = 147

    /** 정본 148 — MVP 소지품 결과(uint16 code, string codeText, int64 gold, items[]). */
    const val MVP_INVENTORY_RESULT = 148

    /** 정본 149 — MVP 스킬 결과(대상별 피해·치명타·처치·남은 HP, 남은 MP, 쿨다운). */
    const val MVP_EFFECT = 149

    /** 정본 152 — MVP 퀘스트 진행(int questId, int progress, int goal, uint8 state, string title). */
    const val MVP_QUEST_UPDATE = 152

    /** 관심 영역에 들어온/나간 엔티티(델타). 정본 프로토콜 §7.3. */
    const val ENTITY_ENTER = 153
    const val ENTITY_LEAVE = 154

    /** MailRead(38) 응답으로 MailResult(128) 뒤에 이어 오는 본문(정본 개정 85bf8d1). */
    const val MAIL_CONTENT = 155

    private val DISPATCHABLE = setOf(
        NONE, LOGIN, CREATE_CHARACTER, ENTER_WORLD, MOVE, ATTACK, CHAT, PING, INVENTORY_LIST,
        USE_ITEM, SKILL_CAST, RESPAWN, MVP_INTERACT, MVP_SHOP_BUY, MVP_SHOP_SELL, MVP_INVENTORY,
        MVP_USE_SKILL, MVP_QUEST_ACCEPT,
        LOGIN_RESULT, CHARACTER_LIST, ENTER_WORLD_RESULT, WORLD_SNAPSHOT, CHAT_BROADCAST,
        ERROR_RESULT, PONG, INVENTORY_LIST_RESULT, INVENTORY_UPDATE, EFFECTS_UPDATE, MAP_CHANGE_RESULT,
        ENTITY_ENTER, ENTITY_LEAVE, MAIL_RESULT, MAIL_CONTENT,
        SKILL_CAST_RESULT, COMBAT_EVENT, DEATH_NOTICE, STAT_UPDATE,
        MVP_NPC_DIALOG, MVP_SHOP_LIST, MVP_INVENTORY_RESULT, MVP_EFFECT, MVP_QUEST_UPDATE,
    )

    /**
     * 처리 가능한 오퍼코드인지. opcode 0(None)과 그 밖의 미지 오퍼코드는
     * 받은 프레임을 버리고 로그만 남긴다(연결은 유지).
     */
    fun isDispatchable(opcode: Int): Boolean = opcode != NONE && opcode in DISPATCHABLE
}

/** 서버 오류 코드(일부). 표시용 문구만 클라이언트에 둔다. */
object ServerError {
    const val NONE = 0
    const val BAD_REQUEST = 1
    const val INVALID_CREDENTIALS = 2
    const val ACCOUNT_BANNED = 3
    const val ACCOUNT_NOT_FOUND = 4
    const val CHARACTER_NOT_FOUND = 5
    const val DUPLICATE_CHARACTER_NAME = 6
    const val INVALID_CHARACTER_NAME = 7
    const val NOT_IN_WORLD = 8
    const val RATE_LIMITED = 9
    const val SERVER_FULL = 10
    const val UNSUPPORTED_VERSION = 11
    const val INTERNAL_ERROR = 12
    const val SESSION_EXPIRED = 13
    const val TARGET_NOT_FOUND = 14
    const val ALREADY_IN_WORLD = 15
    const val CHARACTER_LIMIT_REACHED = 16
    const val NOT_IMPLEMENTED = 17
    const val DEAD = 52

    /** 서버 ErrorCode.DuplicateLogin(61). 새 접속이 이기고 이전 세션에 이 코드를 보낸 뒤 끊는다. */
    const val DUPLICATE_LOGIN = 61

    const val NOT_ENOUGH_GOLD = 18
    const val NOT_ENOUGH_MP = 19
    const val NOT_ENOUGH_ITEM = 20
    const val INVENTORY_FULL = 21
    const val ITEM_NOT_FOUND = 22
    const val REQUIREMENT_NOT_MET = 25
    const val ON_COOLDOWN = 26
    const val MAINTENANCE = 63
    const val CLASS_MISMATCH = 64

    /** 화면 문구 — 건조한 문어체. 서버가 보낸 문장이 있으면 그것을 먼저 쓴다. */
    fun describe(code: Int): String = when (code) {
        NONE -> "ok"
        BAD_REQUEST -> "요청이 온전하지 않다. 다시 시도한다."
        INVALID_CREDENTIALS -> "아이디 또는 비밀번호가 다르다."
        ACCOUNT_BANNED -> "이용이 제한된 계정이다."
        ACCOUNT_NOT_FOUND -> "계정을 찾지 못했다. 이 서버는 새 계정을 받지 않는다."
        CHARACTER_NOT_FOUND -> "그 이름을 찾지 못했다. 목록을 다시 부른다."
        DUPLICATE_CHARACTER_NAME -> "이미 쓰이고 있는 이름이다."
        INVALID_CHARACTER_NAME -> "한글·영문·숫자 2~12자만 쓸 수 있다."
        NOT_IN_WORLD -> "월드로 다시 들어간다."
        RATE_LIMITED -> "요청이 너무 잦다. 잠시 두고 다시 한다."
        SERVER_FULL -> "서버의 자리가 다 찼다. 잠시 뒤 다시 한다."
        UNSUPPORTED_VERSION -> "이 판은 서버가 받지 않는다. 앱을 새로 들어야 한다."
        INTERNAL_ERROR -> "서버가 답하지 못했다. 잠시 뒤 다시 한다."
        SESSION_EXPIRED -> "세션이 끊겼다. 다시 이름을 밝혀야 한다."
        TARGET_NOT_FOUND -> "그 대상은 이미 사라졌다."
        ALREADY_IN_WORLD -> "이미 월드에 들어와 있다."
        CHARACTER_LIMIT_REACHED -> "이름은 셋까지 세울 수 있다."
        NOT_IMPLEMENTED -> "아직 열리지 않은 길이다."
        NOT_ENOUGH_GOLD -> "골드가 모자란다."
        NOT_ENOUGH_MP -> "마나가 모자란다."
        NOT_ENOUGH_ITEM -> "재료가 모자란다."
        INVENTORY_FULL -> "소지품이 가득 찼다."
        ITEM_NOT_FOUND -> "그 물건을 찾지 못했다."
        REQUIREMENT_NOT_MET -> "아직 쓸 수 없는 물건이다."
        ON_COOLDOWN -> "아직 숨을 고르는 중이다."
        DUPLICATE_LOGIN -> "다른 곳에서 같은 계정으로 들어왔다. 이 연결은 닫힌다."
        DEAD -> "캐릭터가 쓰러져 있다."
        MAINTENANCE -> "서버가 점검 중이다. 잠시 뒤 다시 한다."
        CLASS_MISMATCH -> "이 길에서는 쓸 수 없다."
        else -> "알 수 없는 응답($code)"
    }
}

class ProtocolException(message: String) : Exception(message)

/** 리틀엔디언 본문 작성기. */
class PacketWriter(capacity: Int = 128) {
    private val buffer = ByteArrayOutputStream(capacity)

    fun writeByte(value: Int) {
        buffer.write(value and 0xFF)
    }

    fun writeBool(value: Boolean) = writeByte(if (value) 1 else 0)

    fun writeUInt16(value: Int) {
        buffer.write(value and 0xFF)
        buffer.write((value ushr 8) and 0xFF)
    }

    fun writeInt32(value: Int) {
        buffer.write(value and 0xFF)
        buffer.write((value ushr 8) and 0xFF)
        buffer.write((value ushr 16) and 0xFF)
        buffer.write((value ushr 24) and 0xFF)
    }

    fun writeInt64(value: Long) {
        for (shift in 0..56 step 8) {
            buffer.write(((value ushr shift) and 0xFF).toInt())
        }
    }

    /**
     * uint16 바이트 길이 + UTF-8 본문.
     * 길이 상한은 서버 PacketWriter와 같은 **문자 수(UTF-16 code unit) 512** 다.
     * 바이트 수로 검사하면 한글 171자에서 잘못 거절한다.
     */
    fun writeString(value: String) {
        if (value.length > ProtocolConstants.MAX_STRING_LENGTH) {
            throw ProtocolException("string longer than ${ProtocolConstants.MAX_STRING_LENGTH} characters")
        }
        val bytes = value.toByteArray(Charsets.UTF_8)
        if (bytes.size > 0xFFFF) throw ProtocolException("문자열이 너무 깁니다")
        writeUInt16(bytes.size)
        buffer.write(bytes)
    }

    fun toByteArray(): ByteArray = buffer.toByteArray()
}

/** 리틀엔디언 본문 읽기. 범위를 넘으면 ProtocolException. */
class PacketReader(private val data: ByteArray) {
    private var offset = 0

    val remaining: Int get() = data.size - offset

    fun readByte(): Int {
        ensure(1)
        return data[offset++].toInt() and 0xFF
    }

    fun readBool(): Boolean = readByte() != 0

    fun readUInt16(): Int {
        ensure(2)
        val value = (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)
        offset += 2
        return value
    }

    fun readInt32(): Int {
        ensure(4)
        val value = (data[offset].toInt() and 0xFF) or
            ((data[offset + 1].toInt() and 0xFF) shl 8) or
            ((data[offset + 2].toInt() and 0xFF) shl 16) or
            ((data[offset + 3].toInt() and 0xFF) shl 24)
        offset += 4
        return value
    }

    fun readInt64(): Long {
        ensure(8)
        var value = 0L
        for (i in 0 until 8) {
            value = value or ((data[offset + i].toLong() and 0xFF) shl (8 * i))
        }
        offset += 8
        return value
    }

    fun readString(): String {
        val length = readUInt16()
        ensure(length)
        val value = String(data, offset, length, Charsets.UTF_8)
        offset += length
        return value
    }

    private fun ensure(count: Int) {
        if (count < 0 || offset + count > data.size) {
            throw ProtocolException("본문이 모자랍니다: $count 바이트 필요, ${remaining} 남음")
        }
    }
}

/** 디코드된 프레임 하나. */
class Frame(val opcode: Int, val body: ByteArray)

object FrameCodec {

    fun encode(opcode: Int, body: ByteArray = ByteArray(0)): ByteArray {
        val payload = ProtocolConstants.HEADER_SIZE + body.size
        if (payload > ProtocolConstants.MAX_PAYLOAD_SIZE) {
            throw ProtocolException("프레임이 너무 큽니다: $payload")
        }
        val frame = ByteArray(ProtocolConstants.LENGTH_PREFIX_SIZE + payload)
        writeUInt32Le(frame, 0, payload)
        frame[ProtocolConstants.LENGTH_PREFIX_SIZE] = ProtocolConstants.VERSION
        writeUInt16Le(frame, ProtocolConstants.LENGTH_PREFIX_SIZE + 1, opcode)
        System.arraycopy(body, 0, frame, ProtocolConstants.LENGTH_PREFIX_SIZE + ProtocolConstants.HEADER_SIZE, body.size)
        return frame
    }

    private fun writeUInt32Le(target: ByteArray, at: Int, value: Int) {
        target[at] = (value and 0xFF).toByte()
        target[at + 1] = ((value ushr 8) and 0xFF).toByte()
        target[at + 2] = ((value ushr 16) and 0xFF).toByte()
        target[at + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun writeUInt16Le(target: ByteArray, at: Int, value: Int) {
        target[at] = (value and 0xFF).toByte()
        target[at + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    /**
     * 소켓/웹소켓에서 받은 바이트를 쌓아 두고 완성된 프레임을 하나씩 꺼낸다.
     * 웹소켓 메시지 하나에 프레임 하나가 오지만, 조각나거나 여러 개가 붙어 와도 처리한다.
     */
    class Decoder {
        private var buffer = ByteArray(8 * 1024)
        private var count = 0

        /** 아직 프레임으로 덜린 바이트 수. */
        val buffered: Int get() = count

        fun reset() {
            count = 0
        }

        fun feed(data: ByteArray) {
            if (count + data.size > buffer.size) {
                var target = buffer.size
                while (target < count + data.size) target *= 2
                buffer = buffer.copyOf(target)
            }
            System.arraycopy(data, 0, buffer, count, data.size)
            count += data.size
        }

        /** 완성된 프레임이 없으면 null. 프로토콜 위반이면 ProtocolException. */
        fun next(): Frame? {
            if (count < ProtocolConstants.LENGTH_PREFIX_SIZE) return null
            val length = (buffer[0].toInt() and 0xFF) or
                ((buffer[1].toInt() and 0xFF) shl 8) or
                ((buffer[2].toInt() and 0xFF) shl 16) or
                ((buffer[3].toInt() and 0xFF) shl 24)
            if (length < ProtocolConstants.HEADER_SIZE) {
                throw ProtocolException("프레임 길이가 너무 작습니다: $length")
            }
            if (length > ProtocolConstants.MAX_PAYLOAD_SIZE) {
                throw ProtocolException("프레임 길이가 너무 큽니다: $length")
            }
            val total = ProtocolConstants.LENGTH_PREFIX_SIZE + length
            if (count < total) return null

            val version = buffer[4]
            if (version != ProtocolConstants.VERSION) {
                throw ProtocolException("프로토콜 버전 불일치: $version")
            }
            val opcode = (buffer[5].toInt() and 0xFF) or ((buffer[6].toInt() and 0xFF) shl 8)
            val body = buffer.copyOfRange(
                ProtocolConstants.LENGTH_PREFIX_SIZE + ProtocolConstants.HEADER_SIZE,
                total
            )
            val rest = count - total
            if (rest > 0) System.arraycopy(buffer, total, buffer, 0, rest)
            count = rest
            return Frame(opcode, body)
        }
    }
}
