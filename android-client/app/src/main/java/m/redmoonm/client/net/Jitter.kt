package m.redmoonm.client.net

import kotlin.random.Random

/**
 * 재시도 지연에 붙이는 지터(±비율).
 *
 * 여러 기기가 같은 순간에 끊기면(서버 재기동·AP 교체) 같은 백오프로 동시에 몰려드는
 * thunder herd 가 생긴다. 지연을 ±비율만큼 흩뿌려 그 동시성을 깬다.
 * 비율 0(기본)이면 지터가 없어 단위 테스트의 기대값이 그대로다.
 */
fun interface Jitter {

    fun apply(delayMs: Long): Long

    companion object {
        /** 지터 없음. 테스트·결정적 동작용. */
        val NONE = Jitter { delayMs -> delayMs }

        /** 지연을 [ratio]만큼 ± 흩뿌린다(ratio 0.2 → 80%·120% 사이). 0 미만은 0으로 본다. */
        fun ratio(ratio: Double, random: Random = Random.Default): Jitter {
            val bounded = ratio.coerceIn(0.0, 1.0)
            if (bounded == 0.0) return NONE
            return Jitter { delayMs ->
                val spread = (delayMs * bounded).toLong()
                if (spread <= 0L) delayMs else delayMs + random.nextLong(-spread, spread + 1)
            }
        }
    }
}
