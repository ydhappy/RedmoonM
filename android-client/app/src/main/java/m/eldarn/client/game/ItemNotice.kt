package m.eldarn.client.game

/**
 * 소모품 사용 결과의 회복량.
 * 서버 `InventoryUpdate(112)` 의 `notice` 는 `"회복 물약(소) x1 사용 · HP +120"` 처럼
 * 실제 회복량을 담아 보낸다(`GameCore.Inventory.UseMvpConsumableAsync`). 그 문구에서 숫자만 읽는다.
 * 문구가 바뀌어 못 읽으면 0 — 그래도 HP·MP 는 10Hz 스냅샷이 확정해 준다.
 */
data class ItemUseFeedback(val hp: Int, val mp: Int, val itemName: String) {
    val any: Boolean get() = hp > 0 || mp > 0
}

object ItemNotice {

    private val hpPattern = Regex("""HP\s*\+(\d+)""")
    private val mpPattern = Regex("""MP\s*\+(\d+)""")
    private val usePattern = Regex("""^(.+?)\s*x\d+\s*사용""")

    fun parse(notice: String): ItemUseFeedback {
        val hp = hpPattern.find(notice)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        val mp = mpPattern.find(notice)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        val name = usePattern.find(notice)?.groupValues?.getOrNull(1)?.trim() ?: ""
        return ItemUseFeedback(hp, mp, name)
    }
}
