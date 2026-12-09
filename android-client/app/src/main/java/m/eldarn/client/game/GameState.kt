package m.eldarn.client.game

import m.eldarn.client.protocol.ChatBroadcastMsg
import m.eldarn.client.protocol.EntitySnapshotMsg
import m.eldarn.client.protocol.InventoryItemMsg
import m.eldarn.client.protocol.MvpInventoryItemMsg
import m.eldarn.client.protocol.MvpInventoryResultMsg
import m.eldarn.client.protocol.MvpNpcDialogMsg
import m.eldarn.client.protocol.MvpShopListMsg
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
 * 전투 이벤트 1건(140 `CombatEvent` 또는 149 `MvpEffect` 의 대상 1건).
 * 렌더러가 프레임에서 꺼내 데미지·치명타·회복 수치와 피격 모션을 한 번만 낸다.
 * (예전에는 스냅샷 HP 감소를 보고 추정했는데, 서버 확정값이 오므로 그 추정은 없앴다.)
 */
class CombatPing(
    val attackerId: Int,
    val targetId: Int,
    val damage: Int,
    val critical: Boolean,
    val killed: Boolean,
    val kind: Int,
    val skillId: String,
    val hpLeft: Int,
    val atMs: Long,
    /** 회복 이벤트인가(149 의 heal). */
    val heal: Boolean = false,
    /** 맞지 않았음(PvP 회피). */
    val miss: Boolean = false,
)

/** 경험치·골드 획득 1건 — 화면에 "+12 EXP" 로 잠깐 띄운다. */
class GainPing(val exp: Int, val gold: Long, val atMs: Long)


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

    /** 하단 아이템 퀵슬롯 — 소지품(111·112)의 소모품으로 다시 묶인다. */
    @Volatile
    var quickSlots: QuickSlotBar = QuickSlotBar.empty()
        private set

    /** MVP 소지품(148). 상점 판매 목록의 정본이며 entryId 가 없다(슬롯 번호만). */
    @Volatile
    var mvpInventory: List<MvpInventoryItemMsg> = emptyList()
        private set

    /** 열려 있는 NPC 대화 팝업(146). null 이면 닫힘. */
    @Volatile
    var npcDialog: NpcDialogState? = null
        private set

    /** 열려 있는 상점 팝업(147). null 이면 닫힘. */
    @Volatile
    var shop: ShopState? = null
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

    /** 쓰러진 상태(141 DeathNotice 수신 ~ 142 StatUpdate/스냅샷 HP>0). */
    @Volatile
    var dead: Boolean = false
        private set

    @Volatile
    var deadSinceMs: Long = 0
        private set

    /** 서버가 알려 준 자동 부활까지 남은 초(사망 시점 기준). */
    @Volatile
    var respawnSeconds: Int = 0
        private set

    /** 이번 사망의 경험치 패널티. */
    @Volatile
    var deathPenaltyExp: Int = 0
        private set

    @Volatile
    var deathKiller: String = ""
        private set

    /** 마지막 레벨업 시각·레벨(0 이면 없음). */
    @Volatile
    var levelUpAtMs: Long = 0
        private set

    @Volatile
    var levelUpLevel: Int = 0
        private set

    /** 스킬 id → 다시 쓸 수 있는 절대 시각(ms). */
    private val cooldownReadyAt = java.util.concurrent.ConcurrentHashMap<Int, Long>()

    private val combatQueue = ArrayDeque<CombatPing>()
    private val gainQueue = ArrayDeque<GainPing>()

    /** 스냅샷을 한 번이라도 반영했는가 — 첫 스냅샷은 경험치·레벨의 기준선이다. */
    private var snapshotBaseline = false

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
            quickSlots = QuickSlotBar.empty()
            mvpInventory = emptyList()
            npcDialog = null
            shop = null
            combatQueue.clear()
            gainQueue.clear()
            cooldownReadyAt.clear()
            dead = false
            deadSinceMs = 0
            respawnSeconds = 0
            deathPenaltyExp = 0
            deathKiller = ""
            levelUpAtMs = 0
            levelUpLevel = 0
            snapshotBaseline = false
        }
    }

    // ------------------------------------------------------------ 전투·스킬

    fun pushCombat(ping: CombatPing) {
        synchronized(lock) {
            combatQueue.addLast(ping)
            while (combatQueue.size > MAX_COMBAT_QUEUE) combatQueue.removeFirst()
        }
    }

    /** 렌더러가 프레임마다 꺼낸다(꺼낸 뒤 큐는 빈 상태). */
    fun drainCombat(into: MutableList<CombatPing>): Int {
        synchronized(lock) {
            while (combatQueue.isNotEmpty()) into.add(combatQueue.removeFirst())
        }
        return into.size
    }

    fun pushGain(exp: Int, gold: Long, nowMs: Long) {
        if (exp <= 0 && gold <= 0L) return
        synchronized(lock) {
            gainQueue.addLast(GainPing(exp, gold, nowMs))
            while (gainQueue.size > MAX_GAIN_QUEUE) gainQueue.removeFirst()
        }
    }

    fun drainGains(into: MutableList<GainPing>): Int {
        synchronized(lock) {
            while (gainQueue.isNotEmpty()) into.add(gainQueue.removeFirst())
        }
        return into.size
    }

    /** 스킬을 보낼 때/응답 받을 때 쿨다운을 건다. */
    fun setCooldown(skillId: Int, readyAtMs: Long) {
        if (readyAtMs <= 0L) cooldownReadyAt.remove(skillId) else cooldownReadyAt[skillId] = readyAtMs
    }

    fun clearCooldown(skillId: Int) {
        cooldownReadyAt.remove(skillId)
    }

    fun cooldownReadyAt(skillId: Int): Long = cooldownReadyAt[skillId] ?: 0L

    fun cooldownLeftMs(skillId: Int, nowMs: Long): Long =
        (cooldownReadyAt(skillId) - nowMs).coerceAtLeast(0L)

    /** 남은 쿨다운 비율(0..1) — 버튼 위 부채꼴 오버레이용. */
    fun cooldownRatio(skillId: Int, totalMs: Int, nowMs: Long): Float {
        if (totalMs <= 0) return 0f
        return (cooldownLeftMs(skillId, nowMs).toFloat() / totalMs).coerceIn(0f, 1f)
    }

    fun markDead(killer: String, penaltyExp: Int, respawnSeconds: Int, nowMs: Long) {
        synchronized(lock) {
            dead = true
            deadSinceMs = nowMs
            deathKiller = killer
            deathPenaltyExp = penaltyExp
            this.respawnSeconds = respawnSeconds.coerceAtLeast(0)
            targetId = null
        }
    }

    fun clearDead() {
        dead = false
        respawnSeconds = 0
    }

    /** 자동 부활까지 남은 초(올림). 서버가 자동 부활시키므로 0이 되면 곧 StatUpdate 가 온다. */
    fun respawnInSeconds(nowMs: Long): Int {
        if (!dead || respawnSeconds <= 0) return 0
        val elapsed = ((nowMs - deadSinceMs) / 1000L).toInt()
        return (respawnSeconds - elapsed).coerceAtLeast(0)
    }

    /** 142 StatUpdate — 부활·장비 변경 뒤 확정 HP/MP. */
    fun applyStats(hp: Int, maxHp: Int, mp: Int, maxMp: Int) {
        synchronized(lock) {
            val previous = self ?: return
            self = previous.copy(hp = hp, maxHp = maxHp, mp = mp, maxMp = maxMp)
            if (hp > 0) {
                dead = false
                respawnSeconds = 0
            }
        }
    }

    /** 149 MvpEffect 의 mpLeft — 마나 소모를 즉시 반영한다. */
    fun applyMp(mp: Int) {
        synchronized(lock) {
            val previous = self ?: return
            self = previous.copy(mp = mp.coerceAtLeast(0))
        }
    }

    /** 스킬·피격 결과의 남은 HP — 스냅샷 전에 대상/내 HP 를 먼저 맞춘다. */
    fun applyHp(hp: Int) {
        synchronized(lock) {
            val previous = self ?: return
            self = previous.copy(hp = hp.coerceAtLeast(0))
            if (hp > 0) {
                dead = false
                respawnSeconds = 0
            }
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

            // 부활(142 가 오기 전 스냅샷으로 먼저 확인되는 경우) — HP 가 살아 있으면 사망 상태를 푼다.
            if (dead && msg.hp > 0) {
                dead = false
                respawnSeconds = 0
            }

            // 경험치·골드가 늘었으면 "+N EXP" 표시용으로 남긴다(사망 패널티로 줄어든 것은 표시하지 않는다).
            // 첫 스냅샷은 기준선이다 — 입장 직후 저장된 경험치를 "획득"으로 띄우거나 레벨업으로 오인하지 않는다.
            val gainedExp = if (snapshotBaseline) msg.exp - previousSelf!!.exp else 0
            val gainedGold = if (snapshotBaseline) msg.gold - previousSelf!!.gold else 0L
            if (gainedExp > 0 || gainedGold > 0L) {
                gainQueue.addLast(GainPing(gainedExp, gainedGold, nowMs))
                while (gainQueue.size > MAX_GAIN_QUEUE) gainQueue.removeFirst()
            }
            if (snapshotBaseline && msg.level > previousSelf!!.level) {
                levelUpAtMs = nowMs
                levelUpLevel = msg.level
            }
            snapshotBaseline = true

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
            // 새 입장에서는 다음 스냅샷이 다시 기준선이다(저장된 경험치를 획득으로 오인하지 않는다).
            snapshotBaseline = false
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
            // 소모품이 바뀌었으면 퀵슬롯도 다시 묶는다(수량 0 이 된 칸은 빈 칸이 된다).
            quickSlots = QuickSlotBar.bind(items)
        }
    }

    // ------------------------------------------------------------ NPC 대화 · 상점 · 아이템

    /** `MvpNpcDialog(146)` — 대화 팝업을 연다. 상점 목록(147)은 곧 이어서 온다. */
    fun openNpcDialog(msg: MvpNpcDialogMsg) {
        synchronized(lock) {
            npcDialog = NpcDialogState.of(msg)
            // 다른 NPC 의 상점이 열려 있었다면 닫는다(대화와 상점은 한 흐름이다).
            if (shop != null && shop?.npcId != msg.npcId) shop = null
        }
    }

    fun closeNpcDialog() {
        synchronized(lock) {
            npcDialog = null
            shop = null
        }
    }

    /** 대화 팝업은 그대로 두고 상점만 닫는다(선택지로 돌아간다). */
    fun closeShop() {
        synchronized(lock) {
            shop = null
        }
    }

    /**
     * `MvpShopList(147)` — 상점 진열. 대화를 거치지 않고 목록이 먼저 와도 연다.
     * 판매 목록은 이미 받은 148(소지품)에서 만들고, 없으면 빈 목록으로 시작한다(MvpInventory(67)로 채운다).
     */
    fun openShop(msg: MvpShopListMsg) {
        synchronized(lock) {
            val previous = shop
            val gold = self?.gold ?: previous?.gold ?: 0L
            val fresh = ShopState.fromShopList(msg, gold).copy(
                sellRows = previous?.takeIf { it.npcId == msg.npcId }?.sellRows
                    ?: ShopState.sellRowsFrom(mvpInventory),
            )
            shop = fresh
            // 대화(146)가 먼저 오지 않은 경우에도 팝업 뒤에 NPC 를 그려 둔다.
            npcDialog = npcDialog?.takeIf { it.npcId == msg.npcId }
                ?: NpcDialogState(
                    npcId = msg.npcId,
                    kind = NpcKind.SHOP,
                    name = msg.title.ifBlank { NpcCatalog.byId(msg.npcId)?.name ?: "상점" },
                    text = NpcCatalog.byId(msg.npcId)?.dialog ?: "무엇을 사시겠습니까?",
                    options = listOf("닫기"),
                )
        }
    }

    /** `MvpInventoryResult(148)` — 골드·소지품이 확정된다(상점 구매·판매의 결과). */
    fun applyMvpInventory(result: MvpInventoryResultMsg) {
        synchronized(lock) {
            mvpInventory = result.items
            shop = shop?.withInventory(result)
            // 상점을 거치지 않은 148(소지품 조회)도 골드를 갱신한다.
            val previous = self
            if (previous != null && previous.gold != result.gold) {
                self = previous.copy(gold = result.gold)
            }
        }
    }

    /** 골드만 갱신(서버 148 을 받은 직후 화면 표시용). */
    fun applyGold(gold: Long) {
        synchronized(lock) {
            val previous = self ?: return
            self = previous.copy(gold = gold)
        }
    }

    /** 퀵슬롯 한 칸을 쓸 수 있는가 — 빈 칸·사망·대기 중이면 안 된다. */
    fun quickSlotRequest(index: Int): ItemUseRequest? {
        if (dead) return null
        return quickSlots.useRequest(index)
    }

    /** 상점 팝업의 선택·탭·스크롤·수량을 화면에서 바꾼다(서버 응답 전의 로컬 조작). */
    fun mutateShop(block: (ShopState) -> ShopState) {
        synchronized(lock) {
            val current = shop ?: return
            shop = block(current)
        }
    }

    /** 상점 요청이 거절되었을 때 잠금을 풀어 다시 누를 수 있게 한다. */
    fun failShopPending() {
        synchronized(lock) {
            shop = shop?.withPending(false)
        }
    }

    /** 상점 요청을 보냈을 때 버튼 잠금. */
    fun markShopPending() {
        synchronized(lock) {
            shop = shop?.withPending(true)
        }
    }

    /** 아이템 사용 뒤 퀵슬롯 수량만 먼저 줄인다(112 가 오면 통째로 다시 묶인다). */
    fun consumeQuickSlot(index: Int, count: Int) {
        synchronized(lock) {
            val current = quickSlots.slot(index) ?: return
            if (!current.filled) return
            val left = (current.quantity - count).coerceAtLeast(0)
            val next = quickSlots.slots.toMutableList()
            next[index] = if (left <= 0) {
                QuickSlot.empty(index)
            } else {
                current.copy(quantity = left)
            }
            quickSlots = QuickSlotBar(next)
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
            .map { it to manhattan(selfX, selfY, it.mover.toX, it.mover.toY) }
            .filter { it.second <= range }
            .minByOrNull { it.second }
            ?.first
    }

    fun entity(id: Int): RenderEntity? = entityMap[id]

    companion object {
        const val MAX_CHAT_LINES = 120

        /** 한 프레임에 그릴 수 있는 전투 수치 상한(넘치면 오래된 것부터 버린다). */
        const val MAX_COMBAT_QUEUE = 64
        const val MAX_GAIN_QUEUE = 8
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

/**
 * 맨해튼 거리(|dx|+|dy|) — **서버 `Entity.DistanceTo` 와 같은 전투 거리**.
 * 공격·스킬 사거리 판정은 이 값으로 해야 한다(대각선에서 체비셰프로 재면 서버가 거절한다).
 * 이동(한 번에 8타일)은 반대로 체비셰프다(`GameWorld` 의 `Math.Max`).
 */
fun manhattan(ax: Float, ay: Float, bx: Float, by: Float): Int =
    abs(ax - bx).toInt() + abs(ay - by).toInt()

fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * min(max(t, 0f), 1f)
