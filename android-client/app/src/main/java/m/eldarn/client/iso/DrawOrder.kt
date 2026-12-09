package m.eldarn.client.iso

import m.eldarn.client.render.Motion
import m.eldarn.client.render.MotionPlay

/**
 * 방향별 레이어 순서 — ① 팩의 `draw-order.json` 을 그대로 옮긴 표.
 *
 * 납품 표는 직업 4 × 포즈 3(idle·attack·cast) × 방향 8 이고, 나머지 모션은
 * [Tech001Tables.DRAW_ORDER_POSE] 규칙으로 포즈를 물려받는다
 * (걷기·달리기·방어·회피·상호작용 → idle, 피격·사망 → attack).
 *
 * 레이어 코드: 0 cape(망토·겉옷) · 1 body(몸통·팔·다리) · 2 shield(방패) · 3 weapon(무기).
 * 문자열은 **뒤 → 앞** 순서다(예: `"0132"` = 망토 → 몸통 → 무기 → 방패).
 *
 * 쓰임
 *  - 무기가 몸 앞으로 나오는 방향(위·오른쪽 계열)에서는 공격 궤적·무기 FX 를 **스프라이트 뒤**에,
 *    무기가 몸 뒤로 가는 방향(아래 계열)에서는 **스프라이트 앞**에 그린다 — 칼이 몸을 뚫지 않는다.
 *  - 접지 그림자는 항상 가장 뒤(cape 앞)에 깔린다.
 *  - 이름표·HP 는 가장 앞 레이어 위에 놓는다.
 */
object DrawOrder {
    const val CAPE = 0
    const val BODY = 1
    const val SHIELD = 2
    const val WEAPON = 3

    val LAYER_NAMES = arrayOf("cape", "body", "shield", "weapon")

    /** 직업 × 모션 × 방향의 순서 문자열(뒤→앞). */
    fun orderString(classIndex: Int, motion: Motion, dirIndex: Int): String {
        val c = classIndex.coerceIn(0, Tech001Tables.CHAR_CLASSES.size - 1)
        val m = motion.ordinal.coerceIn(0, MotionPlay.COUNT - 1)
        val d = dirIndex.coerceIn(0, 7)
        return Tech001Tables.DRAW_ORDER[c * Tech001Tables.DRAW_ORDER_STRIDE + m * 8 + d]
    }

    /** 뒤 → 앞 순서의 레이어 코드 배열. 팩이 주지 않은 레이어(방패 없는 직업)는 빠진다. */
    fun order(classIndex: Int, motion: Motion, dirIndex: Int): IntArray {
        val s = orderString(classIndex, motion, dirIndex)
        return IntArray(s.length) { s[it] - '0' }
    }

    /** 레이어가 놓인 깊이 순위(작을수록 뒤). 없으면 -1. */
    fun rank(classIndex: Int, motion: Motion, dirIndex: Int, layer: Int): Int =
        order(classIndex, motion, dirIndex).indexOf(layer)

    /** 무기가 몸보다 앞에 그려지는 방향인가. */
    fun weaponInFront(classIndex: Int, motion: Motion, dirIndex: Int): Boolean =
        rank(classIndex, motion, dirIndex, WEAPON) > rank(classIndex, motion, dirIndex, BODY)

    /** 방패가 몸보다 앞에 그려지는 방향인가(방패 없는 직업은 false). */
    fun shieldInFront(classIndex: Int, motion: Motion, dirIndex: Int): Boolean {
        val s = rank(classIndex, motion, dirIndex, SHIELD)
        return s >= 0 && s > rank(classIndex, motion, dirIndex, BODY)
    }

    /** 가장 앞 레이어(이름표·HP 를 얹는 기준). 비어 있으면 BODY. */
    fun frontLayer(classIndex: Int, motion: Motion, dirIndex: Int): Int =
        order(classIndex, motion, dirIndex).lastOrNull() ?: BODY
}
