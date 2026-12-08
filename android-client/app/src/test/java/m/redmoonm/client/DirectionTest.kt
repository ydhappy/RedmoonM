package m.redmoonm.client

import m.redmoonm.client.render.Direction8
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/**
 * 8방향 매핑 표 검증.
 *
 * 인덱스: 0 down · 1 down_left · 2 left · 3 up_left · 4 up · 5 up_right · 6 right · 7 down_right
 * 각도: down=0°, 시계방향 45° 단위. 화면 y가 아래로 증가하므로 `atan2(-dx, dy)`.
 */
class DirectionTest {

    /** 조이스틱 입력 → 기대 인덱스 표(김유담 님 지시: down=0, 시계방향). */
    private val table = listOf(
        Triple("down", 0f to 1f, Direction8.DOWN),
        Triple("down_left", -0.7071f to 0.7071f, Direction8.DOWN_LEFT),
        Triple("left", -1f to 0f, Direction8.LEFT),
        Triple("up_left", -0.7071f to -0.7071f, Direction8.UP_LEFT),
        Triple("up", 0f to -1f, Direction8.UP),
        Triple("up_right", 0.7071f to -0.7071f, Direction8.UP_RIGHT),
        Triple("right", 1f to 0f, Direction8.RIGHT),
        Triple("down_right", 0.7071f to 0.7071f, Direction8.DOWN_RIGHT),
    )

    @Test
    fun eightVectorsMapToExpectedIndices() {
        for ((name, v, expected) in table) {
            assertEquals("$name 입력의 인덱스", expected, Direction8.indexOf(v.first, v.second))
        }
    }

    @Test
    fun anglesFollowClockwiseOrderFromDown() {
        val expectedAngles = mapOf(
            Direction8.DOWN to 0f,
            Direction8.DOWN_LEFT to 45f,
            Direction8.LEFT to 90f,
            Direction8.UP_LEFT to 135f,
            Direction8.UP to 180f,
            Direction8.UP_RIGHT to 225f,
            Direction8.RIGHT to 270f,
            Direction8.DOWN_RIGHT to 315f,
        )
        for ((index, angle) in expectedAngles) {
            val rad = Math.toRadians(angle.toDouble())
            // 각도 → 벡터(화면 좌표: down 이 +y)
            val dx = -sin(rad).toFloat()
            val dy = cos(rad).toFloat()
            assertEquals("${Direction8.NAMES[index]} 각도", angle, Direction8.angleDeg(dx, dy), 0.01f)
            assertEquals("${Direction8.NAMES[index]} 인덱스", index, Direction8.indexOf(dx, dy))
        }
    }

    @Test
    fun hysteresisKeepsDirectionAtSectorBoundary() {
        // down(0)에서 22.5° 경계: 아직 down 유지
        val atBoundary = vectorFor(22.5f)
        assertEquals("경계 22.5°는 이전 방향 유지", Direction8.DOWN, Direction8.resolve(atBoundary.first, atBoundary.second, Direction8.DOWN))
        // 23° 부터는 down_left 로 넘어간다
        val overBoundary = vectorFor(23f)
        assertEquals("23°는 다음 방향", Direction8.DOWN_LEFT, Direction8.resolve(overBoundary.first, overBoundary.second, Direction8.DOWN))
        // 반대쪽 -22.5° 도 유지, -23° 는 down_right
        val back = vectorFor(337.5f)
        assertEquals("337.5° 유지", Direction8.DOWN, Direction8.resolve(back.first, back.second, Direction8.DOWN))
        val back2 = vectorFor(337f)
        assertEquals("337° 전환", Direction8.DOWN_RIGHT, Direction8.resolve(back2.first, back2.second, Direction8.DOWN))
    }

    @Test
    fun zeroInputKeepsCurrentDirection() {
        assertEquals(Direction8.LEFT, Direction8.resolve(0f, 0f, Direction8.LEFT))
    }

    @Test
    fun smallJitterDoesNotFlipDirection() {
        var dir = Direction8.UP
        // 위쪽을 향한 채 ±5° 떨림 → 유지
        for (deg in listOf(185f, 175f, 185f, 175f)) {
            val v = vectorFor(deg)
            dir = Direction8.resolve(v.first, v.second, dir)
            assertEquals("$deg 떨림에서 방향 유지", Direction8.UP, dir)
        }
    }

    private fun vectorFor(angleDeg: Float): Pair<Float, Float> {
        val rad = Math.toRadians(angleDeg.toDouble())
        return (-sin(rad)).toFloat() to cos(rad).toFloat()
    }
}
