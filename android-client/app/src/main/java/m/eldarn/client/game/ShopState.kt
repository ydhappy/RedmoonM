package m.eldarn.client.game

import m.eldarn.client.protocol.MvpInventoryItemMsg
import m.eldarn.client.protocol.MvpInventoryResultMsg
import m.eldarn.client.protocol.MvpShopListMsg
import kotlin.math.max
import kotlin.math.min

/** 상점 탭. 서버 MVP 상점은 구매(65)와 판매(66) 두 길만 있다. */
enum class ShopTab { BUY, SELL }

/**
 * 상점 줄 하나.
 * - 구매 탭: [key] = `itemId`(MvpShopBuy 에 보낸다), [price] = 상점가, [maxCount] = 한 번에 살 수 있는 수(스택).
 * - 판매 탭: [key] = `slot`(1부터, MvpShopSell 에 보낸다), [price] = 서버가 계산한 개당 판매가, [owned] = 보유 수량.
 */
data class ShopRow(
    val key: Int,
    val code: String,
    val name: String,
    val price: Int,
    val maxCount: Int,
    val owned: Int = 0,
)

/** 구매/판매 요청 한 건(화면이 그대로 보낸다). */
data class ShopOrder(val key: Int, val count: Int)

/**
 * 상점 팝업 상태(불변). 서버 응답이 정본이므로 골드·보유 수량은
 * `MvpInventoryResult(148)` 이 올 때마다 [withInventory] 로 통째로 갈아 끼운다.
 *
 * 서버 계약(`GameCore.Mvp.cs`):
 *  - 구매는 `MvpShopBuy(65){itemId, count, requestId}` → `MvpInventoryResult(148){gold, items}`
 *  - 판매는 `MvpShopSell(66){slot, count, requestId}` → `MvpInventoryResult(148)`
 *  - 수량은 서버가 1~스택(구매)·1~보유(판매)로 클램프하지만, 화면도 같은 범위로 막아 헛요청을 줄인다.
 */
data class ShopState(
    val npcId: Int,
    val title: String,
    val gold: Long,
    val buyRows: List<ShopRow>,
    val sellRows: List<ShopRow>,
    val tab: ShopTab = ShopTab.BUY,
    val selected: Int = 0,
    val scroll: Int = 0,
    val count: Int = 1,
    /** 요청을 보내고 응답(148/ErrorResult)을 기다리는 동안 버튼을 잠근다(중복 구매 방지). */
    val pending: Boolean = false,
) {

    val rows: List<ShopRow> get() = if (tab == ShopTab.BUY) buyRows else sellRows

    val rowCount: Int get() = rows.size

    val selectedRow: ShopRow? get() = rows.getOrNull(selected)

    /** 지금 화면에 보이는 줄 번호들(스크롤 반영). */
    fun visibleIndices(): List<Int> {
        if (rowCount == 0) return emptyList()
        val first = scroll.coerceIn(0, max(0, rowCount - VISIBLE_ROWS))
        val last = min(rowCount, first + VISIBLE_ROWS)
        return (first until last).toList()
    }

    fun withTab(next: ShopTab): ShopState =
        copy(tab = next, selected = 0, scroll = 0, count = 1, pending = false)

    fun withSelection(index: Int): ShopState {
        if (index !in rows.indices) return this
        return copy(selected = index, scroll = scrollToShow(index), count = 1, pending = false)
    }

    fun withScroll(delta: Int): ShopState {
        if (rowCount <= VISIBLE_ROWS) return this
        return copy(scroll = (scroll + delta).coerceIn(0, rowCount - VISIBLE_ROWS))
    }

    /** 수량 ±. 1 미만·최대 초과는 잘라 낸다(최대는 탭에 따라 스택/보유 수량). */
    fun withCount(delta: Int): ShopState {
        val row = selectedRow ?: return this
        val limit = max(1, row.maxCount)
        val next = (count + delta).coerceIn(1, limit)
        return if (next == count) this else copy(count = next)
    }

    /** 한 번에 살/팔 수 있는 최대 수(구매: 스택, 판매: 보유 수량). 0 이면 살 수 없다. */
    fun maxCount(): Int = selectedRow?.let { max(1, it.maxCount) } ?: 0

    /** 이번 거래 금액 = 개당 가격 × 수량. */
    fun total(): Long = selectedRow?.let { it.price.toLong() * count } ?: 0L

    fun canConfirm(): Boolean {
        val row = selectedRow ?: return false
        if (pending || count < 1) return false
        return when (tab) {
            ShopTab.BUY -> row.price > 0 && gold >= total()
            ShopTab.SELL -> row.owned >= count && row.price > 0
        }
    }

    /** 서버가 준 148(골드·소지품)로 골드와 판매 목록을 갱신한다. 고른 줄이 사라지면 첫 줄로 돌아간다. */
    fun withInventory(result: MvpInventoryResultMsg): ShopState {
        val next = copy(
            gold = result.gold,
            sellRows = sellRowsFrom(result.items),
            pending = false,
        )
        val stillThere = next.rows.getOrNull(next.selected)
        return if (stillThere == null && next.rowCount > 0) {
            next.withSelection(min(next.selected, next.rowCount - 1))
        } else if (next.rowCount == 0) {
            next.copy(selected = 0, scroll = 0, count = 1)
        } else {
            next.copy(count = next.count.coerceIn(1, max(1, stillThere!!.maxCount)))
        }
    }

    fun withPending(value: Boolean): ShopState = copy(pending = value)

    /** 구매 요청. 살 수 없는 상태면 null(화면은 안내만 한다). */
    fun buyOrder(): ShopOrder? {
        if (tab != ShopTab.BUY || !canConfirm()) return null
        val row = selectedRow ?: return null
        return ShopOrder(row.key, count)
    }

    /** 판매 요청. 팔 수 없는 상태면 null. */
    fun sellOrder(): ShopOrder? {
        if (tab != ShopTab.SELL || !canConfirm()) return null
        val row = selectedRow ?: return null
        return ShopOrder(row.key, count)
    }

    private fun scrollToShow(index: Int): Int {
        val first = index.coerceAtLeast(0)
        return if (first < scroll) first
        else max(scroll, first - VISIBLE_ROWS + 1)
    }

    companion object {
        /** 한 화면에 보이는 줄 수(HudGeometry·`LayoutContract.SHOP_VISIBLE_ROWS` 와 같다). */
        const val VISIBLE_ROWS = 4

        /** `MvpShopList(147)` 로 상점을 연다. */
        fun fromShopList(list: MvpShopListMsg, gold: Long): ShopState = ShopState(
            npcId = list.npcId,
            title = list.title.ifBlank { "상점" },
            gold = gold,
            buyRows = list.items.map {
                ShopRow(
                    key = it.itemId,
                    code = it.code,
                    name = it.name,
                    price = it.price,
                    maxCount = max(1, it.maxStack),
                )
            },
            sellRows = emptyList(),
        )

        /**
         * 판매 목록 — 서버 148 의 슬롯 그대로. `MvpShopSell` 은 **slot(1부터)** 을 받으므로
         * 여기서 순서를 바꾸면 안 된다(장착 중인 것과 값이 0인 것은 팔 수 없어 뺀다).
         */
        fun sellRowsFrom(items: List<MvpInventoryItemMsg>): List<ShopRow> = items
            .filter { !it.equipped && it.equipSlot.isEmpty() && it.sellPrice > 0 && it.quantity > 0 }
            .map {
                ShopRow(
                    key = it.slot,
                    code = it.code,
                    name = it.name,
                    price = it.sellPrice,
                    maxCount = it.quantity,
                    owned = it.quantity,
                )
            }
    }
}
