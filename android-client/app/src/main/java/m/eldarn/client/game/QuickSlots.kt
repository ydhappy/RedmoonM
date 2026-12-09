package m.eldarn.client.game

import m.eldarn.client.protocol.InventoryItemMsg
import kotlin.math.max

/**
 * 하단 아이템 퀵슬롯 한 칸.
 *
 * `UseItem(14)` 는 **entryId** 를 요구하는데 `MvpInventoryResult(148)` 에는 entryId 가 없다(슬롯 번호만).
 * 그래서 퀵슬롯은 `InventoryList(111)`·`InventoryUpdate(112)` 가 주는 행 id 로 묶는다.
 */
data class QuickSlot(
    val index: Int,
    val entryId: Long,
    val code: String,
    val name: String,
    val quantity: Int,
    val iconIndex: Int,
) {
    val filled: Boolean get() = entryId > 0L && quantity > 0

    companion object {
        fun empty(index: Int) = QuickSlot(index, 0L, "", "", 0, -1)
    }
}

/**
 * 퀵슬롯 8칸(정본 `LayoutContract.QUICK_COUNT`).
 * 소모품(kind 3)만 담고, 소지품이 바뀔 때마다 통째로 다시 묶는다.
 */
class QuickSlotBar(val slots: List<QuickSlot>) {

    fun slot(index: Int): QuickSlot? = slots.getOrNull(index)

    fun entryIdAt(index: Int): Long? = slot(index)?.takeIf { it.filled }?.entryId

    /** 이 칸을 누르면 보낼 `UseItem` 요청(빈 칸이면 null). */
    fun useRequest(index: Int): ItemUseRequest? {
        val s = slot(index) ?: return null
        if (!s.filled) return null
        return ItemUseRequest(s.entryId, 1, s.name, s.iconIndex)
    }

    companion object {
        const val SLOT_COUNT = 8

        fun empty(): QuickSlotBar = QuickSlotBar((0 until SLOT_COUNT).map { QuickSlot.empty(it) })

        /**
         * 소지품 → 퀵슬롯. 서버 목록 순서를 그대로 따르고(장착 장비가 앞에 온다),
         * 소모품만 담는다. 소모품이 8종을 넘으면 앞 8종만 담는다.
         */
        fun bind(inventory: List<InventoryItemMsg>): QuickSlotBar {
            val consumables = inventory
                .filter { isConsumable(it) && it.quantity > 0 }
                .sortedBy { it.entryId }
                .take(SLOT_COUNT)
            val slots = ArrayList<QuickSlot>(SLOT_COUNT)
            for (i in 0 until SLOT_COUNT) {
                val item = consumables.getOrNull(i)
                slots.add(
                    if (item == null) {
                        QuickSlot.empty(i)
                    } else {
                        QuickSlot(
                            index = i,
                            entryId = item.entryId,
                            code = item.itemCode,
                            name = item.name,
                            quantity = item.quantity,
                            iconIndex = ItemIcons.indexFor(item.itemCode, item.kind),
                        )
                    }
                )
            }
            return QuickSlotBar(slots)
        }

        /** 서버 `ItemKinds.Consume = 3`. 시드의 물약·비상 식량이 여기에 든다. */
        fun isConsumable(item: InventoryItemMsg): Boolean =
            item.kind == KIND_CONSUME || item.itemCode.startsWith("potion")

        const val KIND_CONSUME = 3
    }
}

/** `UseItem(14)` 로 보낼 한 건. */
data class ItemUseRequest(
    val entryId: Long,
    val count: Int,
    val name: String,
    val iconIndex: Int,
)

/**
 * 아이템 사용 규칙(순수).
 *
 * 서버 `UseItem` 에는 재사용 대기 개념이 없다(연타하면 그만큼 마시고 그만큼 회복한다).
 * 그래서 **연타로 물약을 한꺼번에 잃지 않도록 화면에서만** 짧게 막는다.
 * 거절(ErrorResult)이 오면 [release] 로 즉시 풀어 다시 누를 수 있게 한다.
 */
class ItemUseGuard(private val cooldownMs: Long = USE_COOLDOWN_MS) {

    private var readyAtMs = 0L

    fun leftMs(nowMs: Long): Long = (readyAtMs - nowMs).coerceAtLeast(0L)

    fun blocked(nowMs: Long): Boolean = nowMs < readyAtMs

    /** 누를 때 호출. 막혔으면 false. */
    fun tryAcquire(entryId: Long, nowMs: Long): Boolean {
        if (blocked(nowMs)) return false
        readyAtMs = nowMs + cooldownMs
        return true
    }

    /** 서버가 거절했으면 대기를 풀어 준다. */
    fun release() {
        readyAtMs = 0L
    }

    companion object {
        /** 0.5초 — 물약 두 개를 연달아 마시는 손맛은 남기고, 미끄러진 손가락 연타는 막는다. */
        const val USE_COOLDOWN_MS = 500L
    }
}

/** 소지품 아이콘(assets/art/items/items-00~09.png) 고르기 — 인벤토리·상점·퀵슬롯이 같은 규칙을 쓴다. */
object ItemIcons {
    const val COUNT = 10

    fun indexFor(code: String, kind: Int): Int = when {
        code.startsWith("potion") || code.contains("potion") -> 2
        kind == 3 -> 2
        code.startsWith("wp_") || kind == 1 -> 0
        code.startsWith("ar_") || kind == 2 -> 1
        code.startsWith("ac_") -> 4
        kind == 0 -> 7
        else -> 3
    }

    fun clamp(index: Int): Int = max(0, index.coerceAtMost(COUNT - 1))
}
