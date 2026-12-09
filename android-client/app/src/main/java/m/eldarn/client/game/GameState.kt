package m.eldarn.client.game

import m.eldarn.client.protocol.ChatBroadcastMsg
import m.eldarn.client.protocol.EntitySnapshotMsg
import m.eldarn.client.protocol.InventoryItemMsg
import m.eldarn.client.protocol.WorldSnapshotMsg
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 서버 스냅샷 주기(10Hz). 새 위치까지 이 시간 동안 보간한다. */
const val SNAPSHOT_INTERVAL_MS = 100f

/**
 * 서버가 준 타일 좌표 사이를 부드럽게 잇는 이동 상태.
 * from → to 를 receivedAtMs 로부터 SNAPSHOT_INTERVAL_MS 동안 선형 보간한다.
 */
data class Mover(
    val fromX: Float,
    val fromY: Float,
    val toX: Float,
    val toY: Float,
    val receivedAtMs: Long,
) {
    fun t(nowMs: Long): Float = ((nowMs - receivedAtMs) / SNAPSHOT_INTERVAL_MS).coerceIn(0f, 1f)

    fun x(nowMs: Long): Float = fromX + (toX - fromX) * t(nowMs)

    fun y(nowMs: Long): Float = fromY + (toY - fromY) * t(nowMs)
}

data class RenderEntity(
    val id: Int,
    val kind: Int,
    val name: String,
    val level: Int,
    val hp: Int,
    val maxHp: Int,
    val mover: Mover,
)

data class SelfInfo(
    val entityId: Int,
    val characterId: Long,
    val name: String,
    val level: Int,
    val exp: Int,
    val hp: Int,
    val maxHp: Int,
    val mp: Int,
    val maxMp: Int,
    val gold: Long,
    val mapId: Int,
    val channel: Int,
    val onlineInChannel: Int,
    val mover: Mover,
)

data class ChatLine(
    val scope: Int,
    val from: String,
    val text: String,
    val atMs: Long,
)

/**
 * 화면이 읽는 게임 상태. 네트워크 스레드(메인 루프)가 갱신하고 렌더 스레드가 읽는다.
 * 갱신은 락 안에서 하고, 읽기는 불변 리스트 참조 하나만 보므로 렌더가 끊기지 않는다.
 */
class GameState {

    private val lock = Any()
    private var entityMap: Map<Int, RenderEntity> = emptyMap()
    private val chatLines = ArrayDeque<ChatLine>()
    private var lastEvent: String? = null

    @Volatile
    var self: SelfInfo? = null
        private set

    @Volatile
    var entities: List<RenderEntity> = emptyList()
        private set

    @Volatile
    var chat: List<ChatLine> = emptyList()
        private set

    @Volatile
    var inventory: List<InventoryItemMsg> = emptyList()
        private set

    @Volatile
    var inventoryGold: Long = 0
        private set

    @Volatile
    var targetId: Int? = null

    @Volatile
    var lastSnapshotAtMs: Long = 0
        private set

    @Volatile
    var pingMs: Long = -1
        private set

    /** 서버 RateLimited(9) 를 받은 뒤 입력을 막는 시각. */
    @Volatile
    var rateLimitedUntilMs: Long = 0
        private set

    fun markRateLimited(nowMs: Long, cooldownMs: Long = 1_000L) {
        rateLimitedUntilMs = nowMs + cooldownMs
    }

    @Volatile
    var notice: String? = null
        private set

    @Volatile
    var noticeAtMs: Long = 0
        private set

    @Volatile
    var inWorld: Boolean = false

    /**
     * 재접속 직후에는 이전 위치에서 보간하지 않고 첫 스냅샷 좌표로 즉시 맞춘다
     * (로컬 위치로 먼저 그리다 순간이동하는 것처럼 보이는 것을 막는다).
     */
    @Volatile
    var snapNextSnapshot: Boolean = false

    fun resetWorld() {
        synchronized(lock) {
            self = null
            entityMap = emptyMap()
            entities = emptyList()
            targetId = null
            lastSnapshotAtMs = 0
            inWorld = false
            inventory = emptyList()
            inventoryGold = 0
        }
    }

    fun clearChat() {
        synchronized(lock) {
            chatLines.clear()
            chat = emptyList()
            lastEvent = null
        }
    }

    fun applySnapshot(msg: WorldSnapshotMsg, nowMs: Long) {
        synchronized(lock) {
            val snap = snapNextSnapshot
            snapNextSnapshot = false
            val previousSelf = self
            val selfMover = if (snap) {
                Mover(msg.x.toFloat(), msg.y.toFloat(), msg.x.toFloat(), msg.y.toFloat(), nowMs)
            } else {
                advance(previousSelf?.mover, msg.x.toFloat(), msg.y.toFloat(), nowMs)
            }
            self = SelfInfo(
                entityId = msg.selfEntityId,
                characterId = previousSelf?.characterId ?: 0L,
                name = previousSelf?.name ?: "",
                level = msg.level,
                exp = msg.exp,
                hp = msg.hp,
                maxHp = msg.maxHp,
                mp = msg.mp,
                maxMp = msg.maxMp,
                gold = msg.gold,
                mapId = msg.mapId,
                channel = msg.channel,
                onlineInChannel = msg.onlineInChannel,
                mover = selfMover,
            )

            val next = ArrayList<RenderEntity>(msg.entities.size)
            for (entity in msg.entities) {
                val previous = entityMap[entity.entityId]
                val mover = if (snap) {
                    Mover(entity.x.toFloat(), entity.y.toFloat(), entity.x.toFloat(), entity.y.toFloat(), nowMs)
                } else {
                    advance(previous?.mover, entity.x.toFloat(), entity.y.toFloat(), nowMs)
                }
                next.add(
                    RenderEntity(
                        id = entity.entityId,
                        kind = entity.kind,
                        name = entity.name,
                        level = entity.level,
                        hp = entity.hp,
                        maxHp = entity.maxHp,
                        mover = mover,
                    )
                )
            }
            entityMap = next.associateBy { it.id }
            entities = next
            lastSnapshotAtMs = nowMs
            inWorld = true

            // 같은 문구가 10Hz로 반복되므로 직전 것과 다를 때만 로그에 남긴다.
            for (event in msg.events) {
                if (event.isNotBlank() && event != lastEvent) {
                    lastEvent = event
                    appendLocked(ChatLine(ChatBroadcastMsg.SCOPE_SYSTEM, "", event, nowMs))
                }
            }

            // 사라진 대상은 선택 해제
            targetId?.let { if (!entityMap.containsKey(it)) targetId = null }
        }
    }

    /** 로그인/월드 진입 때 이름·캐릭터 id를 먼저 채워 둔다. */
    fun primeSelf(characterId: Long, name: String, entityId: Int) {
        synchronized(lock) {
            val previous = self
            self = SelfInfo(
                entityId = entityId,
                characterId = characterId,
                name = name,
                level = previous?.level ?: 1,
                exp = previous?.exp ?: 0,
                hp = previous?.hp ?: 0,
                maxHp = previous?.maxHp ?: 0,
                mp = previous?.mp ?: 0,
                maxMp = previous?.maxMp ?: 0,
                gold = previous?.gold ?: 0,
                mapId = previous?.mapId ?: 0,
                channel = previous?.channel ?: 0,
                onlineInChannel = previous?.onlineInChannel ?: 0,
                mover = previous?.mover ?: Mover(0f, 0f, 0f, 0f, System.currentTimeMillis()),
            )
            inWorld = true
        }
    }

    /**
     * 델타(153)로 들어온 엔티티를 더한다. 첫 진입에서는 곧 WorldSnapshot 이 전체 목록을 주므로
     * 이 목록은 스냅샷 전 한 프레임을 메우는 용도다.
     */
    fun mergeEntities(incoming: List<EntitySnapshotMsg>, nowMs: Long) {
        if (incoming.isEmpty()) return
        synchronized(lock) {
            val next = LinkedHashMap(entityMap)
            for (entity in incoming) {
                if (self?.entityId == entity.entityId) continue
                val previous = next[entity.entityId]
                val mover = if (snapNextSnapshot || previous == null) {
                    Mover(entity.x.toFloat(), entity.y.toFloat(), entity.x.toFloat(), entity.y.toFloat(), nowMs)
                } else {
                    advance(previous.mover, entity.x.toFloat(), entity.y.toFloat(), nowMs)
                }
                next[entity.entityId] = RenderEntity(
                    id = entity.entityId,
                    kind = entity.kind,
                    name = entity.name,
                    level = entity.level,
                    hp = entity.hp,
                    maxHp = entity.maxHp,
                    mover = mover,
                )
            }
            entityMap = next
            entities = next.values.toList()
        }
    }

    /** 델타(154)로 빠진 엔티티를 지운다. */
    fun removeEntities(ids: List<Int>) {
        if (ids.isEmpty()) return
        synchronized(lock) {
            val next = LinkedHashMap(entityMap)
            for (id in ids) next.remove(id)
            entityMap = next
            entities = next.values.toList()
            targetId?.let { if (!next.containsKey(it)) targetId = null }
        }
    }

    /** 포털·맵 전환(145) 결과를 현재 위치에 반영한다. */
    fun applyMapChange(mapId: Int, mapName: String, x: Int, y: Int, nowMs: Long) {
        synchronized(lock) {
            val previous = self ?: return
            self = previous.copy(
                mapId = mapId,
                mover = Mover(x.toFloat(), y.toFloat(), x.toFloat(), y.toFloat(), nowMs),
            )
            snapNextSnapshot = true
        }
    }

    fun appendChat(message: ChatBroadcastMsg, nowMs: Long) {
        synchronized(lock) {
            appendLocked(ChatLine(message.scope, message.from, message.text, nowMs))
        }
    }

    fun appendSystem(text: String, nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            appendLocked(ChatLine(ChatBroadcastMsg.SCOPE_SYSTEM, "", text, nowMs))
        }
    }

    private fun appendLocked(line: ChatLine) {
        chatLines.addLast(line)
        while (chatLines.size > MAX_CHAT_LINES) chatLines.removeFirst()
        chat = chatLines.toList()
    }

    fun setInventory(items: List<InventoryItemMsg>, gold: Long) {
        synchronized(lock) {
            inventory = items
            inventoryGold = gold
        }
    }

    fun setPing(ms: Long) {
        pingMs = ms
    }

    fun showNotice(text: String, nowMs: Long = System.currentTimeMillis()) {
        notice = text
        noticeAtMs = nowMs
    }

    /** 현재 시각에 그릴 위치의 자기 자신. */
    fun selfPosition(nowMs: Long): FloatArray? {
        val me = self ?: return null
        return floatArrayOf(me.mover.x(nowMs), me.mover.y(nowMs))
    }

    /** 사거리 안에서 가장 가까운 몬스터. */
    fun nearestMonster(range: Int): RenderEntity? {
        val me = self ?: return null
        val selfX = me.mover.toX
        val selfY = me.mover.toY
        return entities
            .asSequence()
            .filter { it.kind == EntitySnapshotMsg.KIND_MONSTER && it.hp > 0 }
            .map { it to chebyshev(selfX, selfY, it.mover.toX, it.mover.toY) }
            .filter { it.second <= range }
            .minByOrNull { it.second }
            ?.first
    }

    fun entity(id: Int): RenderEntity? = entityMap[id]

    companion object {
        const val MAX_CHAT_LINES = 120
    }
}

private fun advance(previous: Mover?, newX: Float, newY: Float, nowMs: Long): Mover =
    if (previous == null) {
        Mover(newX, newY, newX, newY, nowMs)
    } else {
        Mover(previous.x(nowMs), previous.y(nowMs), newX, newY, nowMs)
    }

fun chebyshev(ax: Float, ay: Float, bx: Float, by: Float): Int =
    max(abs(ax - bx).toInt(), abs(ay - by).toInt())

fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * min(max(t, 0f), 1f)
