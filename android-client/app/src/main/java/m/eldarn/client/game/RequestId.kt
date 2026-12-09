package m.eldarn.client.game

/**
 * 상점 멱등 키(`MvpShopBuy(65)`·`MvpShopSell(66)` 의 `requestId`).
 *
 * 서버는 빈 값이면 `BadRequest`, 64자를 넘으면 역시 거절하고, 같은 키로 다시 오면 **저장된 결과를 그대로**
 * 돌려주며 골드를 두 번 바꾸지 않는다(`EconomyLedger`). 그래서 요청마다 새 값이어야 하고,
 * 같은 요청을 재전송하고 싶을 때만 같은 값을 다시 쓴다.
 */
object RequestId {

    const val MAX_LENGTH = 64

    /** 시각(36진) + 순번만 쓴다 — 같은 밀리초에 두 번 보내도 순번이 달라 겹치지 않는다. */
    fun make(prefix: String, nowMs: Long, sequence: Int): String {
        val safePrefix = prefix.filter { it.isLetterOrDigit() || it == '-' }.ifEmpty { "req" }
        val value = "$safePrefix-${java.lang.Long.toString(nowMs.coerceAtLeast(0L), 36)}-$sequence"
        return value.take(MAX_LENGTH)
    }

    fun shopBuy(nowMs: Long, sequence: Int): String = make("buy", nowMs, sequence)

    fun shopSell(nowMs: Long, sequence: Int): String = make("sell", nowMs, sequence)

    /** 서버 `NormalizeRequestId` 와 같은 조건(1~64자). */
    fun isValid(value: String): Boolean = value.trim().length in 1..MAX_LENGTH
}
