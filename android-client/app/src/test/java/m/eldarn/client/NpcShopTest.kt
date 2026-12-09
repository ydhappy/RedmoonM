package m.eldarn.client

import m.eldarn.client.game.ApproachStatus
import m.eldarn.client.game.NpcApproach
import m.eldarn.client.game.NpcCatalog
import m.eldarn.client.game.NpcDialogAction
import m.eldarn.client.game.NpcDialogState
import m.eldarn.client.game.NpcKind
import m.eldarn.client.game.RequestId
import m.eldarn.client.game.ShopRow
import m.eldarn.client.game.ShopState
import m.eldarn.client.game.ShopTab
import m.eldarn.client.game.ShopState.Companion.sellRowsFrom
import m.eldarn.client.protocol.ClientMessages
import m.eldarn.client.protocol.MvpInventoryItemMsg
import m.eldarn.client.protocol.MvpInventoryResultMsg
import m.eldarn.client.protocol.MvpNpcDialogMsg
import m.eldarn.client.protocol.MvpQuestUpdateMsg
import m.eldarn.client.protocol.MvpShopItemMsg
import m.eldarn.client.protocol.MvpShopListMsg
import m.eldarn.client.protocol.Op
import m.eldarn.client.protocol.PacketReader
import m.eldarn.client.protocol.PacketWriter
import m.eldarn.client.protocol.ProtocolConstants
import m.eldarn.client.render.HudGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NPC 대화(146)·상점(147·148) 연동의 **순수 코어** 시험.
 *
 * 와이어 순서는 `src/Eldarn.Protocol/Messages/MvpMessages.cs`·`docs/03-프로토콜-정본.md` §5 를 그대로 옮겼고,
 * NPC·상품 수치는 `seed/mvp/npcs.json`·`seed/mvp/items.json` 과 1:1 이다.
 * 안드로이드 의존이 없어 kotlinc + JUnit 으로 바로 돈다.
 */
class NpcShopTest {

    // ---------------------------------------------------------------- 시드 카탈로그

    @Test
    fun npcCatalogMatchesMvpSeed() {
        assertEquals(3, NpcCatalog.ALL.size)
        assertEquals(7001, NpcCatalog.byId(7001)?.id)
        assertEquals("상점 상인", NpcCatalog.byId(7001)?.name)
        assertEquals("shop", NpcCatalog.byId(7001)?.kind)
        assertEquals("촌장", NpcCatalog.byId(7002)?.name)
        assertEquals(9001, NpcCatalog.byId(7002)?.questId)
        assertEquals("주민", NpcCatalog.byId(7003)?.name)
        assertEquals("talk", NpcCatalog.byId(7003)?.kind)

        // 스냅샷은 name 만 준다 — 이름으로 되찾는 길이 유일하다.
        assertEquals(7001, NpcCatalog.byName("상점 상인")?.id)
        assertEquals(7002, NpcCatalog.byName(" 촌장 ")?.id)
        assertNull(NpcCatalog.byName("들늑대"))
        assertNull(NpcCatalog.byId(9999))
        assertTrue(NpcCatalog.isShop(7001))
        assertFalse(NpcCatalog.isShop(7002))

        // 서버 MvpInteractRange = 2 (맨해튼).
        assertEquals(2, NpcCatalog.INTERACT_RANGE)
        assertTrue(NpcCatalog.canInteract(0))
        assertTrue(NpcCatalog.canInteract(2))
        assertFalse(NpcCatalog.canInteract(3))

        // 서버 EntityKind.Npc = 2.
        assertEquals(2, NpcCatalog.KIND_NPC)
        assertTrue(NpcCatalog.isNpc(2))
        assertFalse(NpcCatalog.isNpc(1))

        // 서버 MvpNpcKinds 0 shop · 1 quest · 2 talk.
        assertEquals(0, NpcKind.SHOP)
        assertEquals(1, NpcKind.QUEST)
        assertEquals(2, NpcKind.TALK)
    }

    // ---------------------------------------------------------------- 146 대화

    @Test
    fun npcDialogParsesServerFrame() {
        val msg = MvpNpcDialogMsg.parse(dialogBody(7001, NpcKind.SHOP, "상점 상인", "무엇을 사시겠습니까?", listOf("상점 열기", "닫기")))
        assertEquals(7001, msg.npcId)
        assertEquals(NpcKind.SHOP, msg.kind)
        assertEquals("상점 상인", msg.name)
        assertEquals("무엇을 사시겠습니까?", msg.text)
        assertEquals(listOf("상점 열기", "닫기"), msg.options)

        val state = NpcDialogState.of(msg)
        assertTrue(state.isShop)
        assertEquals("상점", state.kindLabel)
        assertEquals(NpcDialogAction.SHOP_OPEN, state.actionAt(0))
        assertEquals(NpcDialogAction.CLOSE, state.actionAt(1))
        // 범위 밖은 닫기로 떨어진다(팝업이 잠기지 않게).
        assertEquals(NpcDialogAction.CLOSE, state.actionAt(9))
    }

    @Test
    fun questDialogOptionsMapToActions() {
        val state = NpcDialogState.of(
            MvpNpcDialogMsg(7002, NpcKind.QUEST, "촌장", "마을 밖 들늑대가 늘었네. 도와주겠나? (들늑대 0/5)", listOf("퀘스트 수락", "닫기"))
        )
        assertFalse(state.isShop)
        assertEquals("임무", state.kindLabel)
        assertEquals(NpcDialogAction.QUEST_ACCEPT, state.actionAt(0))
        assertEquals(NpcDialogAction.CLOSE, state.actionAt(1))

        // 이미 보상까지 받은 퀘스트의 "완료됨" 은 아무 것도 하지 않는다.
        val done = NpcDialogState(7002, NpcKind.QUEST, "촌장", "고맙네", listOf("완료됨", "닫기"))
        assertEquals(NpcDialogAction.NONE, done.actionAt(0))
    }

    // ---------------------------------------------------------------- 147 상점 목록

    @Test
    fun shopListParsesWithWireOnlyCodeText() {
        val body = shopListBody(
            7001,
            "상점 상인",
            listOf(
                MvpShopItemMsg(2001, "potion_hp_s", "회복 물약(소)", 10, 4, 50),
                MvpShopItemMsg(1001, "iron_sword", "무쇠 장검", 1200, 420, 1),
            ),
        )
        val msg = MvpShopListMsg.parse(body)
        assertEquals(0, msg.code)
        assertEquals(7001, msg.npcId)
        assertEquals("상점 상인", msg.title)
        assertEquals(2, msg.items.size)
        assertEquals(2001, msg.items[0].itemId)
        assertEquals("potion_hp_s", msg.items[0].code)
        assertEquals(10, msg.items[0].price)
        assertEquals(4, msg.items[0].sellPrice)
        assertEquals(50, msg.items[0].maxStack)

        val shop = ShopState.fromShopList(msg, gold = 100L)
        assertEquals(7001, shop.npcId)
        assertEquals(2, shop.rowCount)
        assertEquals(ShopTab.BUY, shop.tab)
        assertEquals(0, shop.selected)
        assertEquals("회복 물약(소)", shop.selectedRow?.name)
        assertEquals(10L, shop.total())
        assertTrue(shop.canConfirm())
        assertEquals(50, shop.maxCount())
    }

    @Test
    fun shopCountAndGoldRules() {
        val shop = shopWith(listOf(ShopRow(2001, "potion_hp_s", "회복 물약(소)", 10, 50)), gold = 25L)
        // 수량은 1~스택(구매)으로 잘린다.
        assertEquals(1, shop.withCount(-1).count)
        assertEquals(3, shop.withCount(1).withCount(1).count)
        assertEquals(50, shop.withCount(999).count)
        assertEquals(500L, shop.withCount(999).total())
        // 골드가 모자라면 실행할 수 없다(서버 NotEnoughGold 를 미리 막는다).
        assertFalse(shop.withCount(999).canConfirm())
        assertNull(shop.withCount(999).buyOrder())
        assertTrue(shop.canConfirm())
        assertEquals(2001, shop.buyOrder()?.key)
        assertEquals(1, shop.buyOrder()?.count)
    }

    @Test
    fun shopScrollKeepsSelectionVisible() {
        val rows = (0 until 7).map { ShopRow(2000 + it, "item$it", "물품$it", 10, 50) }
        val shop = shopWith(rows, gold = 10_000L)
        // 화면 한 번에 4줄 — HudGeometry.SHOP_VISIBLE_ROWS 와 같아야 한다.
        assertEquals(m.eldarn.client.render.LayoutContract.SHOP_VISIBLE_ROWS, ShopState.VISIBLE_ROWS)
        assertEquals(listOf(0, 1, 2, 3), shop.visibleIndices())
        assertEquals(listOf(1, 2, 3, 4), shop.withScroll(1).visibleIndices())
        // 스크롤은 행 수 - 보이는 수 를 넘지 않는다.
        assertEquals(3, shop.withScroll(99).scroll)
        // 5번째 줄을 고르면 화면이 그 줄을 보여 주도록 따라 내려간다.
        val selected = shop.withSelection(5)
        assertEquals(5, selected.selected)
        assertTrue(selected.visibleIndices().contains(5))
    }

    // ---------------------------------------------------------------- 65·66 패킷

    @Test
    fun shopBuyAndSellPacketsMatchDoc() {
        val buy = ClientMessages.mvpShopBuy(2001, 3, "buy-abc-1")
        val buyFrame = PacketReader(buy.drop(4).toByteArray())
        assertEquals(ProtocolConstants.VERSION.toInt(), buyFrame.readByte())
        assertEquals(Op.MVP_SHOP_BUY, buyFrame.readUInt16())
        assertEquals(2001, buyFrame.readInt32())
        assertEquals(3, buyFrame.readInt32())
        assertEquals("buy-abc-1", buyFrame.readString())

        val sell = ClientMessages.mvpShopSell(2, 1, "sell-abc-2")
        val sellFrame = PacketReader(sell.drop(4).toByteArray())
        assertEquals(ProtocolConstants.VERSION.toInt(), sellFrame.readByte())
        assertEquals(Op.MVP_SHOP_SELL, sellFrame.readUInt16())
        assertEquals(2, sellFrame.readInt32())
        assertEquals(1, sellFrame.readInt32())
        assertEquals("sell-abc-2", sellFrame.readString())

        // 오퍼코드 값은 정본 §4 그대로.
        assertEquals(64, Op.MVP_INTERACT)
        assertEquals(65, Op.MVP_SHOP_BUY)
        assertEquals(66, Op.MVP_SHOP_SELL)
        assertEquals(67, Op.MVP_INVENTORY)
        assertEquals(146, Op.MVP_NPC_DIALOG)
        assertEquals(147, Op.MVP_SHOP_LIST)
        assertEquals(148, Op.MVP_INVENTORY_RESULT)
    }

    @Test
    fun requestIdIsUniqueAndValid() {
        val a = RequestId.shopBuy(1_767_000_000_000L, 1)
        val b = RequestId.shopBuy(1_767_000_000_000L, 2)
        assertTrue(RequestId.isValid(a))
        assertTrue(RequestId.isValid(b))
        assertFalse(a == b)
        assertTrue(a.length <= RequestId.MAX_LENGTH)
        assertFalse(RequestId.isValid(""))
        assertEquals("req", RequestId.make("", 0L, 0).substringBefore('-'))
        // 접두어에 쓸 수 없는 문자는 걸러진다(서버는 1~64자만 받는다).
        assertTrue(RequestId.make("buy 아이템!", 10L, 1).none { it == '!' })
    }

    // ---------------------------------------------------------------- 148 소지품·판매

    @Test
    fun mvpInventoryResultParsesAndBuildsSellRows() {
        val body = inventoryBody(
            gold = 845L,
            items = listOf(
                MvpInventoryItemMsg(1, 1001, "iron_sword", "무쇠 장검", 1, equipped = true, equipSlot = "weapon", sellPrice = 420),
                MvpInventoryItemMsg(2, 2001, "potion_hp_s", "회복 물약(소)", 7, equipped = false, equipSlot = "", sellPrice = 4),
                MvpInventoryItemMsg(3, 3002, "ruby", "홍옥", 1, equipped = false, equipSlot = "", sellPrice = 0),
            ),
        )
        val msg = MvpInventoryResultMsg.parse(body)
        assertEquals(0, msg.code)
        assertEquals(845L, msg.gold)
        assertEquals(3, msg.items.size)
        assertEquals(2, msg.items[1].slot)
        assertEquals(7, msg.items[1].quantity)
        assertEquals(4, msg.items[1].sellPrice)

        // 판매 가능한 것만, **서버 슬롯 번호 그대로**(장착·가격 0 제외).
        val rows = sellRowsFrom(msg.items)
        assertEquals(1, rows.size)
        assertEquals(2, rows[0].key)
        assertEquals(7, rows[0].maxCount)
        assertEquals(4, rows[0].price)
    }

    @Test
    fun shopSellRulesUseServerSlot() {
        val shop = ShopState.fromShopList(
            MvpShopListMsg.parse(shopListBody(7001, "상점 상인", listOf(MvpShopItemMsg(2001, "potion_hp_s", "회복 물약(소)", 10, 4, 50)))),
            gold = 0L,
        ).withInventory(
            MvpInventoryResultMsg.parse(inventoryBody(0L, listOf(MvpInventoryItemMsg(2, 2001, "potion_hp_s", "회복 물약(소)", 5, false, "", 4)))),
        )
        val sell = shop.withTab(ShopTab.SELL)
        assertEquals(1, sell.rowCount)
        assertEquals(2, sell.selectedRow?.key)
        assertEquals(5, sell.maxCount())
        assertTrue(sell.canConfirm())
        assertEquals(2, sell.sellOrder()?.key)
        // 보유보다 많이 팔 수는 없다 — 서버가 1~보유로 클램프하므로 화면도 5에서 멈춘다.
        assertEquals(5, sell.withCount(99).count)
        assertEquals(20L, sell.withCount(5).total())
    }

    // ---------------------------------------------------------------- 152 퀘스트

    @Test
    fun questUpdateParses() {
        val w = PacketWriter()
        w.writeInt32(9001)
        w.writeInt32(3)
        w.writeInt32(5)
        w.writeByte(1)
        w.writeString("의뢰 #9001")
        val msg = MvpQuestUpdateMsg.parse(w.toByteArray())
        assertEquals(9001, msg.questId)
        assertEquals(3, msg.progress)
        assertEquals(5, msg.goal)
        assertEquals(1, msg.state)
        assertEquals("의뢰 #9001", msg.title)
    }

    // ---------------------------------------------------------------- 접근 정책

    @Test
    fun approachWalksToTwoTilesAndInteracts() {
        val approach = NpcApproach(timeoutMs = 5_000L, stepIntervalMs = 0L)
        // 이미 2타일 안이면 접근하지 않는다(호출자가 바로 상호작용).
        assertNull(approach.begin(7001, selfX = 2, selfY = 4, npcX = 2, npcY = 4, nowMs = 0L))
        assertFalse(approach.active)

        // 14타일 떨어져 있으면 한 번에 8타일까지만 움직인다(서버 1회 이동 상한).
        val step = approach.begin(7001, selfX = 16, selfY = 4, npcX = 2, npcY = 4, nowMs = 0L)
        assertNotNull(step)
        assertEquals(8, step!!.x)
        assertEquals(4, step.y)
        assertEquals(8, step.distance)
        assertTrue(approach.active)

        // 아직 6타일이면 WALKING + 다음 걸음, 2타일이 되면 IN_RANGE 로 끝난다.
        assertEquals(ApproachStatus.WALKING, approach.onSnapshot(8, 4, 2, 4, 10L))
        val next = approach.sendNext(8, 4, 2, 4, 10L)
        assertNotNull(next)
        assertEquals(4, next!!.x)
        assertEquals(ApproachStatus.IN_RANGE, approach.onSnapshot(4, 4, 2, 4, 20L))
        assertFalse(approach.active)
    }

    @Test
    fun approachGivesUpAfterTimeout() {
        val approach = NpcApproach(timeoutMs = 500L, stepIntervalMs = 400L)
        approach.begin(7002, selfX = 13, selfY = 9, npcX = 13, npcY = 5, nowMs = 0L)
        // 걸음 간격이 지나지 않으면 새 걸음을 보내지 않는다.
        assertNull(approach.sendNext(13, 9, 13, 5, 100L))
        assertEquals(ApproachStatus.GAVE_UP, approach.onSnapshot(13, 9, 13, 5, 501L))
        assertFalse(approach.active)
        assertEquals(ApproachStatus.NONE, approach.onSnapshot(13, 9, 13, 5, 900L))
    }

    // ---------------------------------------------------------------- 팝업 배치

    @Test
    fun popupGeometryStaysInsideSafeArea() {
        val geo = HudGeometry(screenW = 2400, screenH = 1080, density = 2.5f, insetLeft = 0, insetTop = 24, insetRight = 0, insetBottom = 24)
        assertTrue(geo.dialogRect.insideOuter(geo.safeRect))
        assertTrue(geo.shopRect.insideOuter(geo.safeRect))
        assertTrue(geo.dialogCloseRect.insideOuter(geo.dialogRect))
        assertTrue(geo.shopCloseRect.insideOuter(geo.shopRect))

        // 단추 터치는 48dp(120 base) 이상.
        val minTouch = geo.px(120)
        assertTrue(geo.dialogOptionRect(0, 2).height >= minTouch)
        assertTrue(geo.dialogOptionRect(0, 2).width >= minTouch)
        assertTrue(geo.dialogCloseRect.width >= minTouch)
        assertTrue(geo.shopConfirmRect.height >= minTouch)
        assertTrue(geo.shopRowRect(0).height >= minTouch)

        // 선택지·행·실행 단추는 서로 겹치지 않는다.
        val option0 = geo.dialogOptionRect(0, 2)
        val option1 = geo.dialogOptionRect(1, 2)
        assertEquals(0, HudGeometry.overlapPx(option0, option1))
        for (i in 0 until 3) {
            assertEquals(0, HudGeometry.overlapPx(geo.shopRowRect(i), geo.shopRowRect(i + 1)))
        }
        assertEquals(0, HudGeometry.overlapPx(geo.shopRowRect(3), geo.shopConfirmRect))

        // 탭·닫기·행·수량·실행 단추가 각각 다른 자리에 있다.
        val geo2 = geo
        assertFalse(geo2.shopBuyTabRect.contains(geo2.shopSellTabRect.centerX.toFloat(), geo2.shopSellTabRect.centerY.toFloat()))
        assertEquals(m.eldarn.client.render.PopupTarget.SHOP_CONFIRM,
            geo2.shopHitTest(geo2.shopConfirmRect.centerX.toFloat(), geo2.shopConfirmRect.centerY.toFloat())?.target)
        assertEquals(m.eldarn.client.render.PopupTarget.DIALOG_OPTION,
            geo2.dialogHitTest(option1.centerX.toFloat(), option1.centerY.toFloat(), 2)?.target)
        assertEquals(m.eldarn.client.render.PopupTarget.SHOP_ROW,
            geo2.shopHitTest(geo2.shopRowRect(2).centerX.toFloat(), geo2.shopRowRect(2).centerY.toFloat())?.target)
    }

    // ---------------------------------------------------------------- 도우미

    private fun shopWith(rows: List<ShopRow>, gold: Long): ShopState = ShopState(
        npcId = 7001,
        title = "상점 상인",
        gold = gold,
        buyRows = rows,
        sellRows = emptyList(),
    )

    /** 서버 `MvpNpcDialogResponse.Encode()` 와 같은 순서. */
    private fun dialogBody(npcId: Int, kind: Int, name: String, text: String, options: List<String>): ByteArray {
        val w = PacketWriter()
        w.writeInt32(npcId)
        w.writeByte(kind)
        w.writeString(name)
        w.writeString(text)
        w.writeInt32(options.size)
        for (option in options) w.writeString(option)
        return w.toByteArray()
    }

    /** 서버 `MvpShopListResponse.Encode()` — code 뒤에 와이어 전용 codeText 가 하나 더 있다. */
    private fun shopListBody(npcId: Int, title: String, items: List<MvpShopItemMsg>): ByteArray {
        val w = PacketWriter()
        w.writeUInt16(0)
        w.writeInt32(npcId)
        w.writeString("E0")
        w.writeString(title)
        w.writeInt32(items.size)
        for (item in items) {
            w.writeInt32(item.itemId)
            w.writeString(item.code)
            w.writeString(item.name)
            w.writeInt32(item.price)
            w.writeInt32(item.sellPrice)
            w.writeInt32(item.maxStack)
        }
        return w.toByteArray()
    }

    /** 서버 `MvpInventoryResponse.Encode()` — code 뒤에 와이어 전용 codeText. */
    private fun inventoryBody(gold: Long, items: List<MvpInventoryItemMsg>): ByteArray {
        val w = PacketWriter()
        w.writeUInt16(0)
        w.writeString("E0")
        w.writeInt64(gold)
        w.writeInt32(items.size)
        for (item in items) {
            w.writeInt32(item.slot)
            w.writeInt32(item.itemId)
            w.writeString(item.code)
            w.writeString(item.name)
            w.writeInt32(item.quantity)
            w.writeBool(item.equipped)
            w.writeString(item.equipSlot)
            w.writeInt32(item.sellPrice)
        }
        return w.toByteArray()
    }
}
