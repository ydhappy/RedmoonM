package m.eldarn.client

import m.eldarn.client.render.Direction8
import m.eldarn.client.render.Motion
import m.eldarn.client.render.MotionPlay
import m.eldarn.client.render.MotionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * 애니메이션 상태머신 전이 표 검증 — **ART-TECH-001 10모션**.
 *
 * | 현재 | 조건 | 다음 |
 * | --- | --- | --- |
 * | IDLE | 이동 입력 | WALK |
 * | WALK | 이동 1.2초 지속 | RUN |
 * | WALK/RUN | 입력 없음 | IDLE |
 * | 어떤 상태 | startAttack 후 420ms | ATTACK |
 * | 어떤 상태 | startCast 후 720ms | CAST |
 * | 어떤 상태 | startHit 후 260ms | HIT |
 * | 어떤 상태 | startBlock/startDodge/startInteract | BLOCK/DODGE/INTERACT |
 * | 어떤 상태 | hp ≤ 0 | DEATH(마지막 프레임 유지) |
 * | DEATH | hp > 0 | IDLE |
 * | HIT | ATTACK 중 피격 | HIT(피격이 이긴다) |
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
    fun hitLasts260ms() {
        val s = MotionState()
        step(s, 0, false)
        s.startHit(500)
        step(s, 550, false)
        assertEquals("피격 중", Motion.HIT, s.motion)
        assertTrue("1.4px 흔들림", abs(s.shakePx) <= 1.41f)
        step(s, 780, false)
        assertEquals("260ms 뒤 복귀", Motion.IDLE, s.motion)
    }

    @Test
    fun castBlockDodgeInteractAreOneShot() {
        val s = MotionState()
        step(s, 0, false)

        s.startCast(1_000)
        step(s, 1_100, false)
        assertEquals("시전", Motion.CAST, s.motion)
        step(s, 1_800, false)
        assertEquals("시전 종료(720ms)", Motion.IDLE, s.motion)

        s.startBlock(2_000)
        step(s, 2_100, false)
        assertEquals("방어", Motion.BLOCK, s.motion)
        step(s, 2_700, false)
        assertEquals("방어 종료(560ms)", Motion.IDLE, s.motion)

        s.startDodge(3_000)
        step(s, 3_050, false)
        assertEquals("회피", Motion.DODGE, s.motion)
        assertTrue("회피는 반투명", s.alpha < 1f)
        step(s, 3_400, false)
        assertEquals("회피 종료(380ms)", Motion.IDLE, s.motion)

        s.startInteract(4_000)
        step(s, 4_100, false)
        assertEquals("상호작용", Motion.INTERACT, s.motion)
        step(s, 4_700, false)
        assertEquals("상호작용 종료(640ms)", Motion.IDLE, s.motion)
    }

    @Test
    fun hitBeatsAttackInPriority() {
        val s = MotionState()
        step(s, 0, false)
        s.startAttack(1_000)
        step(s, 1_050, false)
        assertEquals("공격 중", Motion.ATTACK, s.motion)
        s.startHit(1_060)
        step(s, 1_070, false)
        assertEquals("피격이 공격을 이긴다", Motion.HIT, s.motion)
    }

    @Test
    fun deathHoldsLastFrameThenRevives() {
        val s = MotionState()
        step(s, 0, false, hp = 100)
        s.startHit(0)
        step(s, 10, false, hp = 0)
        assertEquals("HP 0", Motion.DEATH, s.motion)
        // 사망 모션은 8프레임을 800ms 창에 맞춰 끝까지 재생하고 마지막 프레임을 유지한다.
        step(s, 810, false, hp = 0)
        assertEquals("800ms 뒤 마지막 프레임", MotionPlay.frames(Motion.DEATH) - 1, s.frameIndex(810))
        step(s, 2_000, false, hp = 0)
        assertEquals("계속 마지막 프레임", MotionPlay.frames(Motion.DEATH) - 1, s.frameIndex(2_000))
        assertTrue("자동으로 사라지지 않는다(주검 유지)", s.alpha >= 0.44f)
        assertTrue("그림자는 줄어든다", s.shadowScale <= 0.71f)
        step(s, 2_100, false, hp = 100)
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
        for (t in 0..30) walk.update(16f, true, 1f, 0f, 4f, 100, 16L * t)
        for (t in 0..100) run.update(16f, true, 1f, 0f, 4f, 100, 16L * t)
        assertTrue("달리기 위상이 더 빠르다", run.phase > walk.phase)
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

    @Test
    fun stepSequenceFollowsWalkPhase() {
        val state = MotionState()
        var t = 0L
        repeat(6) {
            t += 16L
            state.update(16f, false, 0f, 0f, 0f, 100, t)
        }
        assertEquals("정지 중에는 발소리 없음", 0L, state.stepSeq)
        var steps = 0L
        repeat(60) {
            t += 16L
            state.update(16f, true, 1f, 0f, 4f, 100, t)
            steps = state.stepSeq
        }
        assertTrue("걷기 1초에 8~10스텝: $steps", steps in 8L..10L)
        val kept = state.stepSeq
        repeat(10) {
            t += 16L
            state.update(16f, false, 0f, 0f, 0f, 100, t)
        }
        assertEquals("정지해도 스텝 카운터는 초기화하지 않는다", kept, state.stepSeq)
    }

    // ---------------------------------------------------------------- 10모션 재생

    @Test
    fun tenMotionTableMatchesAssetSpec() {
        assertEquals("모션 10종", 10, MotionPlay.COUNT)
        assertEquals(4, MotionPlay.frames(Motion.IDLE))
        assertEquals(8, MotionPlay.frames(Motion.WALK))
        assertEquals(8, MotionPlay.frames(Motion.RUN))
        assertEquals(8, MotionPlay.frames(Motion.ATTACK))
        assertEquals(8, MotionPlay.frames(Motion.CAST))
        assertEquals(4, MotionPlay.frames(Motion.HIT))
        assertEquals(8, MotionPlay.frames(Motion.DEATH))
        assertEquals(4, MotionPlay.frames(Motion.BLOCK))
        assertEquals(6, MotionPlay.frames(Motion.DODGE))
        assertEquals(6, MotionPlay.frames(Motion.INTERACT))
        assertEquals(6f, MotionPlay.fps(Motion.IDLE), 0.001f)
        assertEquals(16f, MotionPlay.fps(Motion.RUN), 0.001f)
        assertEquals(15f, MotionPlay.fps(Motion.DODGE), 0.001f)
        assertTrue("대기·걷기·달리기는 루프", MotionPlay.loop(Motion.IDLE) && MotionPlay.loop(Motion.WALK) && MotionPlay.loop(Motion.RUN))
        assertTrue("공격은 1회", !MotionPlay.loop(Motion.ATTACK))
    }

    @Test
    fun attackClipShowsAllEightFramesWithinWindow() {
        // 8프레임이 420ms 판정 창 안에서 모두 보여야 한다(마지막 프레임 포함).
        assertEquals(0, MotionPlay.frameIndex(Motion.ATTACK, 0))
        assertEquals(1, MotionPlay.frameIndex(Motion.ATTACK, 60))
        assertEquals(3, MotionPlay.frameIndex(Motion.ATTACK, 200))
        assertEquals(7, MotionPlay.frameIndex(Motion.ATTACK, 419))
        assertEquals("창을 넘어도 마지막 프레임", 7, MotionPlay.frameIndex(Motion.ATTACK, 900))
        assertTrue("8프레임 × 12fps 는 667ms", MotionPlay.specMs(Motion.ATTACK) >= 600L)
    }

    @Test
    fun loopClipsCycleAndDoNotOverrun() {
        val n = MotionPlay.frames(Motion.WALK)
        var sawLast = false
        for (i in 0 until 200) {
            val f = MotionPlay.frameIndex(Motion.WALK, i * 8L)
            assertTrue("프레임 범위", f in 0 until n)
            if (f == n - 1) sawLast = true
        }
        assertTrue("걷기는 마지막 프레임까지 간다", sawLast)
        assertEquals("한 바퀴 뒤 처음", 0, MotionPlay.frameIndex(Motion.WALK, MotionPlay.specMs(Motion.WALK) * n))
    }

    @Test
    fun contactSequenceEmitsFootfallsWhileRunning() {
        val s = MotionState()
        var t = 0L
        repeat(120) {
            t += 16L
            s.update(16f, true, 1f, 0f, 4f, 100, t)
        }
        assertTrue("달리면 접지 카운터가 오른다: ${s.contactSeq}", s.contactSeq >= 4L)
        val perSecond = s.contactSeq.toDouble() / 1.92
        assertTrue("접지는 최대 12회/초: $perSecond", perSecond <= 12.0)
        assertNotEquals("걷기/달리기 접지는 스텝과 별개", 0L, s.contactSeq)
    }
}
