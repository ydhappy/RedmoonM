package m.eldarn.client

import m.eldarn.client.protocol.CharacterListMsg
import m.eldarn.client.protocol.ChatBroadcastMsg
import m.eldarn.client.protocol.ClientMessages
import m.eldarn.client.protocol.EnterWorldMsg
import m.eldarn.client.protocol.ErrorResultMsg
import m.eldarn.client.protocol.InventoryListMsg
import m.eldarn.client.protocol.LoginResultMsg
import m.eldarn.client.protocol.Op
import m.eldarn.client.protocol.PacketReader
import m.eldarn.client.protocol.PongMsg
import m.eldarn.client.protocol.WorldSnapshotMsg
import org.json.JSONObject

/** 골든 벡터의 hex 문자열과 필드 맵을 Kotlin 구현 결과와 비교하기 위한 도우미. */
object VectorSupport {

    fun hexToBytes(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "홀수 hex" }
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            out[i] = ((Character.digit(hex[i * 2], 16) shl 4) or Character.digit(hex[i * 2 + 1], 16)).toByte()
        }
        return out
    }

    fun bytesToHex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) sb.append(((b.toInt() and 0xFF) + 0x100).toString(16).substring(1))
        return sb.toString()
    }

    /** C→S 본문을 다시 인코딩해서 원본 바이트와 같은지 확인한다(인코더 바이트 일치). */
    fun reencode(opcode: Int, body: ByteArray): ByteArray {
        val r = PacketReader(body)
        return when (opcode) {
            Op.LOGIN -> ClientMessages.login(r.readString(), r.readString(), r.readString())
            Op.CREATE_CHARACTER -> ClientMessages.createCharacter(r.readString(), r.readByte())
            Op.ENTER_WORLD -> ClientMessages.enterWorld(r.readInt64(), r.readInt32())
            Op.MOVE -> ClientMessages.move(r.readInt32(), r.readInt32(), r.readUInt16())
            Op.ATTACK -> ClientMessages.attack(r.readInt32(), r.readUInt16())
            // 정본 3필드: string text, uint8 scope, string target(없으면 "")
            Op.CHAT -> ClientMessages.chat(r.readString(), r.readByte(), r.readString())
            Op.PING -> ClientMessages.ping(r.readInt64())
            else -> throw IllegalArgumentException("C→S 오퍼코드가 아닙니다: $opcode")
        }
    }

    /** S→C 본문을 파싱해 필드 맵으로 만든다. */
    fun decodeToFields(opcode: Int, body: ByteArray): Map<String, Any> = when (opcode) {
        Op.LOGIN -> {
            val r = PacketReader(body)
            mapOf("account" to r.readString(), "password" to r.readString(), "resumeToken" to r.readString())
        }

        Op.CREATE_CHARACTER -> {
            val r = PacketReader(body)
            mapOf("name" to r.readString(), "class" to r.readByte())
        }

        Op.ENTER_WORLD -> {
            val r = PacketReader(body)
            mapOf("characterId" to r.readInt64(), "channel" to r.readInt32())
        }

        Op.MOVE -> {
            val r = PacketReader(body)
            mapOf("x" to r.readInt32(), "y" to r.readInt32(), "sequence" to r.readUInt16())
        }

        Op.ATTACK -> {
            val r = PacketReader(body)
            mapOf("targetEntityId" to r.readInt32(), "sequence" to r.readUInt16())
        }

        Op.CHAT -> {
            val r = PacketReader(body)
            val text = r.readString()
            val scope = r.readByte()
            // 0.2.0 정본의 target. 구 2필드 본문은 여기서 ProtocolException(정본 위반)이 된다.
            val target = r.readString()
            mapOf(
                "text" to text, "scope" to scope, "target" to target,
                "utf8Bytes" to text.toByteArray(Charsets.UTF_8).size,
            )
        }

        Op.PING -> {
            val r = PacketReader(body)
            mapOf("clientTimeMs" to r.readInt64())
        }

        Op.LOGIN_RESULT -> {
            val m = LoginResultMsg.parse(body)
            mapOf(
                "success" to m.success, "code" to m.code, "message" to m.message,
                "sessionToken" to m.sessionToken, "accountName" to m.accountName,
                "characterCount" to m.characterCount, "accountCreated" to m.accountCreated,
            )
        }

        Op.CHARACTER_LIST -> {
            val m = CharacterListMsg.parse(body)
            val map = linkedMapOf<String, Any>(
                "code" to m.code, "notice" to m.notice, "count" to m.characters.size,
                "charCount" to m.characters.size,
            )
            m.characters.firstOrNull()?.let { c ->
                map["characters[0].id"] = c.id
                map["characters[0].name"] = c.name
                map["characters[0].class"] = c.characterClass
                map["characters[0].level"] = c.level
                map["characters[0].exp"] = c.exp
                map["characters[0].hp"] = c.hp
                map["characters[0].maxHp"] = c.maxHp
                map["characters[0].gold"] = c.gold
                map["characters[0].mapId"] = c.mapId
                map["characters[0].guild"] = c.guild
            }
            map
        }

        Op.ENTER_WORLD_RESULT -> {
            val m = EnterWorldMsg.parse(body)
            mapOf(
                "success" to m.success, "code" to m.code, "message" to m.message,
                "entityId" to m.entityId, "characterId" to m.characterId, "name" to m.name,
                "class" to m.characterClass, "level" to m.level, "exp" to m.exp, "hp" to m.hp,
                "maxHp" to m.maxHp, "mp" to m.mp, "maxMp" to m.maxMp, "gold" to m.gold,
                "mapId" to m.mapId, "channel" to m.channel, "x" to m.x, "y" to m.y,
            )
        }

        Op.WORLD_SNAPSHOT -> {
            val m = WorldSnapshotMsg.parse(body)
            val map = linkedMapOf<String, Any>(
                "tick" to m.tick, "serverTimeMs" to m.serverTimeMs, "selfEntityId" to m.selfEntityId,
                "hp" to m.hp, "maxHp" to m.maxHp, "mp" to m.mp, "maxMp" to m.maxMp,
                "exp" to m.exp, "level" to m.level, "gold" to m.gold, "x" to m.x, "y" to m.y,
                "mapId" to m.mapId, "channel" to m.channel, "onlineInChannel" to m.onlineInChannel,
                "entityCount" to m.entities.size, "eventCount" to m.events.size,
            )
            m.entities.firstOrNull()?.let { e ->
                map["entities[0].id"] = e.entityId
                map["entities[0].kind"] = e.kind
                map["entities[0].name"] = e.name
                map["entities[0].x"] = e.x
                map["entities[0].y"] = e.y
                map["entities[0].hp"] = e.hp
                map["entities[0].maxHp"] = e.maxHp
                map["entities[0].level"] = e.level
            }
            m.events.firstOrNull()?.let { map["events[0]"] = it }
            map
        }

        Op.CHAT_BROADCAST -> {
            val m = ChatBroadcastMsg.parse(body)
            mapOf(
                "scope" to m.scope, "from" to m.from, "text" to m.text,
                "serverTimeMs" to m.serverTimeMs,
                "utf8Bytes" to m.text.toByteArray(Charsets.UTF_8).size,
            )
        }

        Op.ERROR_RESULT -> {
            val m = ErrorResultMsg.parse(body)
            mapOf("code" to m.code, "message" to m.message, "relatedOpcode" to m.relatedOpcode)
        }

        Op.PONG -> {
            val m = PongMsg.parse(body)
            mapOf(
                "clientTimeMs" to m.clientTimeMs, "serverTimeMs" to m.serverTimeMs,
                "onlinePlayers" to m.onlinePlayers,
            )
        }

        Op.INVENTORY_LIST_RESULT -> {
            val m = InventoryListMsg.parse(body)
            mapOf("code" to m.code, "gold" to m.gold, "count" to m.items.size)
        }

        else -> emptyMap()
    }

    /** 기대 필드(JSON)를 "키=값" 맵으로 펼친다. 목록은 개수와 첫 원소 필드만 본다. */
    fun flattenExpected(fields: JSONObject): Map<String, String> {
        val out = linkedMapOf<String, String>()
        val keys = fields.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            when (val value = fields.get(key)) {
                is JSONObject -> Unit
                is org.json.JSONArray -> {
                    when (key) {
                        "characters" -> {
                            out["charCount"] = value.length().toString()
                            if (value.length() > 0) {
                                val first = value.getJSONObject(0)
                                val inner = first.keys()
                                while (inner.hasNext()) {
                                    val k = inner.next()
                                    out["$key[0].$k"] = first.get(k).toString()
                                }
                            }
                        }

                        "entities" -> {
                            out["entityCount"] = value.length().toString()
                            if (value.length() > 0) {
                                val first = value.getJSONObject(0)
                                val inner = first.keys()
                                while (inner.hasNext()) {
                                    val k = inner.next()
                                    out["$key[0].$k"] = first.get(k).toString()
                                }
                            }
                        }

                        "events" -> {
                            out["eventCount"] = value.length().toString()
                            if (value.length() > 0) out["events[0]"] = value.get(0).toString()
                        }

                        else -> out[key] = value.length().toString()
                    }
                }

                else -> out[key] = value.toString()
            }
        }
        return out
    }

    fun actualToComparable(map: Map<String, Any>): Map<String, String> {
        val out = linkedMapOf<String, String>()
        for ((k, v) in map) {
            out[k] = when (v) {
                is Boolean -> v.toString()
                is Long, is Int -> v.toString()
                else -> v.toString()
            }
        }
        return out
    }
}
