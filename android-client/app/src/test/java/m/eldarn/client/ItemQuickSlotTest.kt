package m.eldarn.client

import m.eldarn.client.game.GameState
import m.eldarn.client.game.ItemIcons
import m.eldarn.client.game.ItemNotice
import m.eldarn.client.game.ItemUseGuard
import m.eldarn.client.game.NpcKind
import m.eldarn.client.game.QuickSlotBar
import m.eldarn.client.protocol.ClientMessages
import m.eldarn.client.protocol.InventoryItemMsg
import m.eldarn.client.protocol.InventoryUpdateMsg
import m.eldarn.client.protocol.MvpInventoryItemMsg
import m.eldarn.client.protocol.MvpInventoryResultMsg
import m.eldarn.client.protocol.MvpNpcDialogMsg
import m.eldarn.client.protocol.MvpShopItemMsg
import m.eldarn.client.protocol.MvpShopListMsg
import m.eldarn.client.protocol.Op
import m.eldarn.client.protocol.PacketReader
import m.eldarn.client.protocol.PacketWriter
import m.eldarn.client.protocol.ProtocolConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 아이템 퀵슬롯·소지품 사용(14·112)과 상태 반영의 **순수 코어** 시험.
 *
 * 서버 `GameCore.Inventory.UseMvpConsumableAsync` 가 `InventoryUpdate(112){code, notice, gold, items}` 를
 * 보내고, notice 에 실제 회복량(`HP +120`)이 들어 있다 — 화면은 그 값을 그대로 띄운다.
 */
class ItemQuickSlotTest {

    // ---------------------------------------------------------------- 14 UseItem

    @Test
    fun useItemPacketMatchesDoc() {
        val frame = ClientMessages.useItem(entryId = 77L, count = 1)
        val r = PacketReader(frame.drop(4).toByteArray())
        assertEquals(ProtocolConstants.VERSION.toInt(), r.readByte())
        assertEquals(Op.USE_ITEM, r.readUInt16())
        assertEquals(14, Op.USE_ITEM)
        assertEquals(77L, r.readInt64())
        assertEquals(1, r.readInt32())
    }

    // ---------------------------------------------------------------- 112 InventoryUpdate

    @Test
    fun inventoryUpdateParsesNoticeAndItems() {
        val body = inventoryUpdateBody(
            code = 0,
            notice = "회복 물약(소) x1 사용 · HP +120",
            gold = 90L,
            items = listOf(
                inventoryItem(1L, "iron_sword", "무쇠 장검", kind = 1, slot = "weapon", quantity = 1, equipped = true),
                inventoryItem(9L, "potion_hp_s", "회복 물약(소)", kind = 3, slot = "", quantity = 2),
            ),
        )
        val msg = InventoryUpdateMsg.parse(body)
        assertEquals(0, msg.code)
        assertEquals("회복 물약(소) x1 사용 · HP +120", msg.notice)
        assertEquals(90L, msg.gold)
        assertEquals(2, msg.items.size)
        assertEquals(9L, msg.items[1].entryId)
        assertEquals(2, msg.items[1].quantity)

        val feedback = ItemNotice.parse(msg.notice)
        assertTrue(feedback.any)
        assertEquals(120, feedback.hp)
        assertEquals(0, feedback.mp)
        assertEquals("회복 물약(소)", feedback.itemName)

        // 실패는 code ≠ 0 + items=[] 로 온다 — 화면은 목록을 갈아 끼우지 않는다.
        val fail = InventoryUpdateMsg.parse(inventoryUpdateBody(1, "이미 가득 차 있습니다", 90L, emptyList()))
        assertEquals(1, fail.code)
        assertEquals(0, fail.items.size)
        assertFalse(ItemNotice.parse(fail.notice).any)
    }

    @Test
    fun itemNoticeReadsMpToo() {
        val feedback = ItemNotice.parse("마나 물약(소) x2 사용 · MP +180")
        assertEquals(0, feedback.hp)
        assertEquals(180, feedback.mp)
        assertEquals("마나 물약(소)", feedback.itemName)
    }

    // ---------------------------------------------------------------- 퀵슬롯 묶기

    @Test
    fun quickSlotBindsOnlyConsumables() {
        val bag = listOf(
            inventoryItem(1L, "iron_sword", "무쇠 장검", kind = 1, slot = "weapon", quantity = 1, equipped = true),
            inventoryItem(4L, "leather_armor", "가죽 상의", kind = 2, slot = "chest", quantity = 1, equipped = true),
            inventoryItem(7L, "potion_hp_s", "회복 물약(소)", kind = 3, slot = "", quantity = 3),
            inventoryItem(8L, "potion_mp_s", "마나 물약(소)", kind = 3, slot = "", quantity = 12),
            inventoryItem(10L, "ruby", "홍옥", kind = 0, slot = "", quantity = 1),
        )
        val bar = QuickSlotBar.bind(bag)
        assertEquals(QuickSlotBar.SLOT_COUNT, bar.slots.size)
        assertEquals(7L, bar.slot(0)?.entryId)
        assertEquals(3, bar.slot(0)?.quantity)
        assertEquals("회복 물약(소)", bar.slot(0)?.name)
        assertEquals(8L, bar.slot(1)?.entryId)
        assertEquals(12, bar.slot(1)?.quantity)
        // 재료·장비는 퀵슬롯에 들어가지 않는다.
        assertFalse(bar.slot(2)?.filled ?: true)
        assertNull(bar.useRequest(2))

        val request = bar.useRequest(1)
        assertEquals(8L, request?.entryId)
        assertEquals(1, request?.count)

        // 소모품이 8종을 넘으면 앞 8종만.
        val many = (0 until 10).map { inventoryItem(100L + it, "potion_x", "물약$it", kind = 3, slot = "", quantity = 1) }
        assertEquals(8, QuickSlotBar.bind(many).slots.count { it.filled })
    }

    @Test
    fun iconsFollowItemKind() {
        assertEquals(2, ItemIcons.indexFor("potion_hp_s", 3))
        assertEquals(0, ItemIcons.indexFor("iron_sword", 1))
        assertEquals(1, ItemIcons.indexFor("leather_armor", 2))
        assertEquals(7, ItemIcons.indexFor("ruby", 0))
        // 범위 밖 인덱스는 0~9 로 잘린다.
        assertEquals(0, ItemIcons.clamp(-3))
        assertEquals(9, ItemIcons.clamp(99))
    }

    // ---------------------------------------------------------------- 사용 가드

    @Test
    fun useGuardBlocksRapidTapsOnly() {
        val guard = ItemUseGuard(cooldownMs = 500L)
        assertTrue(guard.tryAcquire(7L, nowMs = 1_000L))
        assertFalse(guard.tryAcquire(7L, nowMs = 1_200L))
        assertEquals(300L, guard.leftMs(1_200L))
        // 0.5초가 지나면 다시 쓸 수 있다.
        assertTrue(guard.tryAcquire(7L, nowMs = 1_500L))
        // 서버가 거절하면 대기를 즉시 푼다.
        guard.release()
        assertTrue(guard.tryAcquire(7L, nowMs = 1_510L))
    }

    // ---------------------------------------------------------------- GameState 반영

    @Test
    fun gameStateRebindsQuickSlotsFromInventory() {
        val state = GameState()
        state.setInventory(
            listOf(
                inventoryItem(7L, "potion_hp_s", "회복 물약(소)", kind = 3, slot = "", quantity = 2),
                inventoryItem(8L, "potion_mp_s", "마나 물약(소)", kind = 3, slot = "", quantity = 1),
            ),
            gold = 120L,
        )
        assertEquals(7L, state.quickSlots.slot(0)?.entryId)
        assertEquals(2, state.quickSlots.slot(0)?.quantity)
        assertEquals(120L, state.inventoryGold)

        // 사용 직후 화면은 수량을 먼저 줄인다(112 가 오면 통째로 다시 묶인다).
        state.consumeQuickSlot(0, 1)
        assertEquals(1, state.quickSlots.slot(0)?.quantity)
        state.consumeQuickSlot(0, 1)
        assertFalse(state.quickSlots.slot(0)?.filled ?: true)

        // 서버 112 로 수량이 5로 늘면 그대로 다시 묶인다.
        state.setInventory(listOf(inventoryItem(7L, "potion_hp_s", "회복 물약(소)", kind = 3, slot = "", quantity = 5)), gold = 120L)
        assertEquals(5, state.quickSlots.slot(0)?.quantity)
    }

    @Test
    fun gameStateShopAndDialogFlow() {
        val state = GameState()
        state.openNpcDialog(MvpNpcDialogMsg(7001, NpcKind.SHOP, "상점 상인", "무엇을 사시겠습니까?", listOf("상점 열기", "닫기")))
        assertEquals(7001, state.npcDialog?.npcId)
        assertTrue(state.npcDialog?.isShop == true)
        assertNull(state.shop)

        // 147 이 이어서 온다 — 진열이 채워지고 대화 팝업은 그대로 남는다.
        state.openShop(
            MvpShopListMsg.parse(
                shopListBody(
                    listOf(
                        MvpShopItemMsg(2001, "potion_hp_s", "회복 물약(소)", 10, 4, 50),
                        MvpShopItemMsg(2002, "potion_mp_s", "마나 물약(소)", 12, 4, 50),
                    ),
                )
            ),
        )
        assertEquals(2, state.shop?.rowCount)
        assertEquals(7001, state.npcDialog?.npcId)

        // 148 이 골드·소지품을 확정한다(판매 목록도 여기서 만들어진다).
        state.applyMvpInventory(
            MvpInventoryResultMsg.parse(
                inventoryResultBody(
                    gold = 80L,
                    items = listOf(
                        MvpInventoryItemMsg(2, 2001, "potion_hp_s", "회복 물약(소)", 3, false, "", 4),
                    ),
                )
            ),
        )
        assertEquals(80L, state.shop?.gold)
        assertEquals(1, state.shop?.sellRows?.size)
        assertEquals(2, state.shop?.sellRows?.first()?.key)

        state.markShopPending()
        assertTrue(state.shop?.pending == true)
        state.failShopPending()
        assertFalse(state.shop?.pending ?: true)

        // 상점만 닫고 대화로 돌아간 뒤, 대화까지 닫으면 둘 다 사라진다.
        state.closeShop()
        assertNull(state.shop)
        assertEquals(7001, state.npcDialog?.npcId)
        state.closeNpcDialog()
        assertNull(state.npcDialog)
        assertNull(state.shop)
    }

    @Test
    fun resetWorldClearsPopupState() {
        val state = GameState()
        state.openNpcDialog(MvpNpcDialogMsg(7003, NpcKind.TALK, "주민", "요즘 광장에 사람이 많아졌어요.", listOf("닫기")))
        state.setInventory(listOf(inventoryItem(7L, "potion_hp_s", "회복 물약(소)", kind = 3, slot = "", quantity = 1)), 0L)
        state.resetWorld()
        assertNull(state.npcDialog)
        assertNull(state.shop)
        assertFalse(state.quickSlots.slot(0)?.filled ?: true)
    }

    // ---------------------------------------------------------------- 도우미

    private fun inventoryItem(
        entryId: Long,
        code: String,
        name: String,
        kind: Int,
        slot: String,
        quantity: Int,
        equipped: Boolean = false,
    ) = InventoryItemMsg(
        entryId = entryId,
        itemCode = code,
        name = name,
        kind = kind,
        equipSlot = if (equipped) slot else "",
        quantity = quantity,
        enhanceLevel = 0,
        equipped = equipped,
        attack = 0,
        defense = 0,
        requiredLevel = 1,
        sellPrice = 0,
    )

    /** 서버 `InventoryUpdate.Encode()` 와 같은 순서. */
    private fun inventoryUpdateBody(code: Int, notice: String, gold: Long, items: List<InventoryItemMsg>): ByteArray {
        val w = PacketWriter()
        w.writeUInt16(code)
        w.writeString(notice)
        w.writeInt64(gold)
        w.writeInt32(items.size)
        for (item in items) {
            w.writeInt64(item.entryId)
            w.writeString(item.itemCode)
            w.writeString(item.name)
            w.writeByte(item.kind)
            w.writeString(item.equipSlot)
            w.writeInt32(item.quantity)
            w.writeInt32(item.enhanceLevel)
            w.writeBool(item.equipped)
            w.writeInt32(item.attack)
            w.writeInt32(item.defense)
            w.writeInt32(item.requiredLevel)
            w.writeInt32(item.sellPrice)
        }
        return w.toByteArray()
    }

    private fun shopListBody(items: List<MvpShopItemMsg>): ByteArray {
        val w = PacketWriter()
        w.writeUInt16(0)
        w.writeInt32(7001)
        w.writeString("E0")
        w.writeString("상점 상인")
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

    private fun inventoryResultBody(gold: Long, items: List<MvpInventoryItemMsg>): ByteArray {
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
