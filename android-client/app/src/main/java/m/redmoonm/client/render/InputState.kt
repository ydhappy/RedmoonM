package m.redmoonm.client.render

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 조이스틱·버튼 입력 상태. UI 스레드가 쓰고 렌더 스레드가 읽는다.
 * 눌림 표시(스케일 0.94 + 밝기 +10%)를 위해 마지막으로 누른 대상을 함께 보관한다.
 */
class InputState {

    @Volatile
    var joystickActive: Boolean = false

    @Volatile
    var joyX: Float = 0f

    @Volatile
    var joyY: Float = 0f

    @Volatile
    var attackPressed: Boolean = false

    @Volatile
    var pressedTarget: HudTarget? = null

    @Volatile
    var pressedIndex: Int = -1

    /** 드롭다운 열림 상태. 열려 있으면 공격·스킬 입력을 막는다. */
    @Volatile
    var menuOpen: Boolean = false

    /** 채팅 펼침(4줄) 여부. 기본은 접힘(2줄) — 화면 아래 1/4을 비워 둔다. */
    @Volatile
    var chatExpanded: Boolean = false

    /** 플로팅 조이스틱 원점(화면 px)과 반지름. 손가락을 댄 자리에 그린다. */
    @Volatile
    var joyOriginX: Float = 0f

    @Volatile
    var joyOriginY: Float = 0f

    @Volatile
    var joyRadius: Float = 0f

    val magnitude: Float get() = hypot(joyX, joyY)

    val dirX: Int
        get() = if (magnitude < DEAD_ZONE) 0 else cos(angleRad()).roundToInt()

    val dirY: Int
        get() = if (magnitude < DEAD_ZONE) 0 else sin(angleRad()).roundToInt()

    val running: Boolean get() = magnitude >= 0.8f

    private fun angleRad(): Double {
        val raw = atan2(joyY.toDouble(), joyX.toDouble())
        val step = Math.PI / 4
        return (raw / step).roundToInt() * step
    }

    fun clearPress() {
        pressedTarget = null
        pressedIndex = -1
    }

    companion object {
        const val DEAD_ZONE = 0.20f
    }
}
