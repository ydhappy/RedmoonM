package m.eldarn.client

import m.eldarn.client.render.Direction8
import m.eldarn.client.render.Motion
import m.eldarn.client.render.MotionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * 애니메이션 상태머신 전이 표 검증.
 *
 * | 현재 | 조건 | 다음 |
 * | --- | --- | --- |
 * | IDLE | 이동 입력 | WALK |
 * | WALK | 이동 1.2초 지속 | RUN |
 * | WALK/RUN | 입력 없음 | IDLE |
 * | 어떤 상태 | attack() 후 420ms | ATTACK |
 * | 어떤 상태 | hit() 후 90ms | HIT |
 * | 어떤 상태 | hp ≤ 0 | DEAD(종료 상태) |
 * | DEAD | hp > 0 | IDLE |
 * | ATTACK | 이동 입력 | 공격이 끝나면 RUN/WALK(입력 유지) |
 */
class MotionStateTest {

    private fun step(
        state: MotionState,
        nowMs: Long,
        moving: Boolean,
        dx: Float = 0f,
        dy: Float = 0f,
        hp: Int = 100,
        speed: Float = 4f,
    ) {
        state.update(16f, moving, dx, dy, speed, hp, nowMs)
    }

    @Test
    fun idleWalkRunIdleTransitions() {
        val s = MotionState()
        step(s, 0, false)
        assertEquals("정지", Motion.IDLE, s.motion)

        step(s, 100, true, 1f, 0f)
        assertEquals("이동 시작", Motion.WALK, s.motion)
        assertEquals("오른쪽", Direction8.RIGHT, s.direction)

        step(s, 1_000, true, 1f, 0f)
        assertEquals("1.2초 전", Motion.WALK, s.motion)

        step(s, 1_400, true, 1f, 0f)
        assertEquals("1.2초 지속 후 달리기", Motion.RUN, s.motion)

        step(s, 1_416, false)
        assertEquals("멈추면 정지", Motion.IDLE, s.motion)
        assertTrue("정지 시 바운스는 숨쉬기(±1px)만", abs(s.bouncePx) <= 1.01f)
    }

    @Test
    fun attackOverridesWalkAndEndsInWalk() {
        val s = MotionState()
        step(s, 0, true, 1f, 0f)
        s.startAttack(100)
        step(s, 150, true, 1f, 0f)
        assertEquals("공격 중", Motion.ATTACK, s.motion)
        assertTrue("돌진 12px 이하", s.lungePx in 0f..12f)
        step(s, 530, true, 1f, 0f)
        assertEquals("420ms 뒤 복귀", Motion.WALK, s.motion)
    }

    @Test
    fun attackLungePeaksAtNinetiethMillisecond() {
        val s = MotionState()
        step(s, 0, false)
        s.startAttack(1_000)
        step(s, 1_090, false)
        assertEquals("90ms 돌진 최대", 12f, s.lungePx, 0.01f)
        step(s, 1_420, false)
        assertEquals("복귀 완료 0px", 0f, s.lungePx, 0.01f)
    }

    @Test
    fun hitLasts90ms() {
        val s = MotionState()
        step(s, 0, false)
        s.startHit(500)
        step(s, 550, false)
        assertEquals("피격 중", Motion.HIT, s.motion)
        assertTrue("1px 흔들림", abs(s.shakePx) <= 1.01f)
        step(s, 600, false)
        assertEquals("90ms 뒤 복귀", Motion.IDLE, s.motion)
    }

    @Test
    fun deadFadesAndRevives() {
        val s = MotionState()
        step(s, 0, false, hp = 100)
        s.startHit(0)
        step(s, 10, false, hp = 0)
        assertEquals("HP 0", Motion.DEAD, s.motion)
        step(s, 300, false, hp = 0)
        assertEquals("0.6초의 절반", 0.5f, s.alpha, 0.05f)
        step(s, 700, false, hp = 0)
        assertEquals("완전히 사라짐", 0f, s.alpha, 0.001f)
        assertTrue("그림자 축소", s.shadowScale <= 0.41f)
        step(s, 800, false, hp = 100)
        assertEquals("부활", Motion.IDLE, s.motion)
        assertEquals("알파 복구", 1f, s.alpha, 0.001f)
    }

    @Test
    fun walkPoseNumbersStayInRange() {
        val s = MotionState()
        step(s, 0, true, 1f, 0f)
        var minBounce = 0f
        var maxBounce = 0f
        var minShadow = 2f
        var maxShadow = 0f
        var maxRotation = 0f
        for (t in 0..200) {
            step(s, 16L * t, true, 1f, 0f)
            minBounce = minOf(minBounce, s.bouncePx)
            maxBounce = maxOf(maxBounce, s.bouncePx)
            minShadow = minOf(minShadow, s.shadowScale)
            maxShadow = maxOf(maxShadow, s.shadowScale)
            maxRotation = maxOf(maxRotation, abs(s.rotationDeg))
        }
        assertEquals("바운스는 -3px 까지", -3f, minBounce, 0.05f)
        assertTrue("바운스는 0을 넘지 않는다", maxBounce <= 0.01f)
        assertTrue("그림자는 0.9~1.05", minShadow >= 0.899f && maxShadow <= 1.051f)
        assertTrue("좌우 이동 회전은 1.5° 이내", maxRotation <= 1.51f)
        assertTrue("스쿼시 scaleY 0.97~1.03", s.scaleY in 0.96f..1.04f)
        assertTrue("스쿼시 scaleX 0.97~1.03", s.scaleX in 0.96f..1.04f)
    }

    @Test
    fun runningAdvancesPhaseFasterThanWalking() {
        val walk = MotionState()
        val run = MotionState()
        // walk: 1.2초 이전 구간만
        for (t in 0..30) walk.update(16f, true, 1f, 0f, 4f, 100, 16L * t)
        // run: 1.2초 지속 후 같은 시간만큼
        for (t in 0..100) run.update(16f, true, 1f, 0f, 4f, 100, 16L * t)
        val walkPhase = walk.phase
        val runPhase = run.phase
        assertTrue("달리기 위상이 더 빠르다", runPhase > walkPhase)
    }

    @Test
    fun verticalDirectionUsesBiggerSway() {
        val up = MotionState()
        for (t in 0..80) up.update(16f, true, 0f, -1f, 4f, 100, 16L * t)
        var maxUp = 0f
        for (t in 81..160) {
            up.update(16f, true, 0f, -1f, 4f, 100, 16L * t)
            maxUp = maxOf(maxUp, abs(up.rotationDeg))
        }
        assertTrue("상하 이동 회전은 2.5° 까지", maxUp > 2.0f && maxUp <= 2.51f)
        assertEquals("위쪽 방향", Direction8.UP, up.direction)
    }

    /**
     * 발소리 동기(2026-12-09): 걷기 위상이 π를 넘을 때마다 stepSeq 가 1씩 증가한다.
     * 9스텝/초 → 1초 걷기에 약 9회. 렌더러는 두 번에 한 번(4.5회/초)만 재생한다.
     */
    @Test
    fun stepSequenceFollowsWalkPhase() {
        val state = MotionState()
        var t = 0L
        repeat(6) {
            t += 16L
            state.update(16f, false, 0f, 0f, 0f, 100, t)
        }
        assertEquals("정지 중에는 발소리 없음", 0L, state.stepSeq)
        // 1초 걷기(60프레임 × 16ms = 960ms)
        var steps = 0L
        repeat(60) {
            t += 16L
            state.update(16f, true, 1f, 0f, 4f, 100, t)
            steps = state.stepSeq
        }
        assertTrue("걷기 1초에 8~10스텝: $steps", steps in 8L..10L)
        // 정지로 돌아가면 위상이 0으로 돌아가고 카운터는 유지된다.
        val kept = state.stepSeq
        repeat(10) {
            t += 16L
            state.update(16f, false, 0f, 0f, 0f, 100, t)
        }
        assertEquals("정지해도 스텝 카운터는 초기화하지 않는다", kept, state.stepSeq)
    }
}
