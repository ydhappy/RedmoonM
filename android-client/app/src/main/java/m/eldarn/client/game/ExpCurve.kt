package m.eldarn.client.game

import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 경험치 곡선 — 서버 `MvpFormulas.ExpToNext` 와 같은 식.
 *
 * `expToNext(L) = round(60 × L^1.55)` (L<1 이면 0, 상한 60레벨).
 * 서버 스냅샷의 `exp` 는 **현재 레벨 구간에서 쌓인 값**이므로(레벨업 때 차감),
 * EXP 바 비율은 `exp / expToNext(level)` 이다.
 *
 * 이전 화면은 `exp % 1000` 으로 나눠 1레벨(필요 60)에서 바가 6%에서 시작하고
 * 10레벨(필요 2,129)에서는 47%에서 멈춘 것처럼 보였다 — 그 오차를 없앤다.
 */
object ExpCurve {

    const val LEVEL_CAP = 60

    fun expToNext(level: Int): Int =
        if (level < 1) 0 else (60.0 * level.toDouble().pow(1.55)).roundToInt()

    /** 0..1 — 바 채움 비율. */
    fun ratio(exp: Int, level: Int): Float {
        val need = expToNext(level).coerceAtLeast(1)
        return (exp.toFloat() / need).coerceIn(0f, 1f)
    }
}
