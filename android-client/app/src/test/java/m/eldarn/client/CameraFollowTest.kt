package m.eldarn.client

import m.eldarn.client.render.CameraFollow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * 카메라 추적 계약(2026-12-09 리니지1 판독 반영).
 *
 * - 첫 프레임은 즉시 맞춘다(스냅).
 * - 데드존(0.22타일) 안의 흔들림은 카메라를 움직이지 않는다.
 * - 추종 곡선은 프레임률과 무관하다(같은 경과 시간 → 같은 위치, 오차 2% 이내).
 * - 최대 지연 2.2타일을 넘지 않고, 3.5타일을 넘는 점프는 스냅한다.
 * - 충격 흔들림은 주어진 시간 뒤 0으로 돌아온다.
 */
class CameraFollowTest {

    @Test
    fun firstUpdateSnapsToTarget() {
        val cam = CameraFollow()
        cam.update(10f, 20f, 16.7f, 0L)
        assertEquals(10f, cam.x, 0.0001f)
        assertEquals(20f, cam.y, 0.0001f)
        assertTrue(cam.active)
    }

    @Test
    fun deadZoneKeepsCameraStill() {
        val cam = CameraFollow()
        cam.update(10f, 10f, 16.7f, 0L)
        // 데드존(0.22타일) 안쪽 이동 — 카메라 고정
        cam.update(10.15f, 10.15f, 16.7f, 16L)
        cam.update(10.10f, 10.05f, 16.7f, 33L)
        assertEquals(10f, cam.x, 0.0001f)
        assertEquals(10f, cam.y, 0.0001f)
    }

    @Test
    fun followIsFrameRateIndependent() {
        val a = CameraFollow()
        val b = CameraFollow()
        a.update(0f, 0f, 16.7f, 0L)
        b.update(0f, 0f, 16.7f, 0L)
        // 같은 1초를 60fps(16.67ms)로 / 30fps(33.3ms)로 진행
        var t = 0L
        repeat(60) { i ->
            t = (i + 1) * 16.67.toLong()
            a.update(3f, 0f, 16.67f, t)
        }
        var t2 = 0L
        repeat(30) { i ->
            t2 = (i + 1) * 33.3.toLong()
            b.update(3f, 0f, 33.3f, t2)
        }
        // 데드존 0.22타일을 뺀 나머지 목표(2.78)로 수렴하는 정도가 비슷해야 한다.
        assertEquals(a.x, b.x, a.x * 0.02f + 0.02f)
    }

    @Test
    fun lagIsClampedAndJumpSnaps() {
        val cam = CameraFollow()
        cam.update(0f, 0f, 16.7f, 0L)
        cam.update(3f, 0f, 16.7f, 16L)   // 1프레임 3타일 이동 → 최대 지연 2.2 안으로 당김
        val lag = abs(3f - cam.x)
        assertTrue("lag=$lag", lag <= 2.21f)
        cam.update(100f, 0f, 16.7f, 32L) // 3.5타일 초과 → 스냅
        assertEquals(100f, cam.x, 0.0001f)
    }

    @Test
    fun impulseDecaysToZero() {
        val cam = CameraFollow()
        cam.update(0f, 0f, 16.7f, 0L)
        cam.impulse(2.4f, 80L, 1_000L)
        var moved = false
        for (i in 0..10) {
            cam.update(0f, 0f, 16.7f, 1_000L + i * 8L)
            if (abs(cam.shakeX) > 0.0f || abs(cam.shakeY) > 0.0f) moved = true
        }
        assertTrue("흔들림이 발생해야 한다", moved)
        cam.update(0f, 0f, 16.7f, 1_100L)
        assertEquals(0f, cam.shakeX, 0.0001f)
        assertEquals(0f, cam.shakeY, 0.0001f)
    }

    @Test
    fun weakerImpulseDoesNotOverrideStrongerOne() {
        val cam = CameraFollow()
        cam.update(0f, 0f, 16.7f, 0L)
        cam.impulse(3f, 100L, 1_000L)
        val before = abs(cam.shakeX) + abs(cam.shakeY)
        cam.impulse(0.5f, 100L, 1_010L)
        cam.update(0f, 0f, 16.7f, 1_016L)
        val after = abs(cam.shakeX) + abs(cam.shakeY)
        assertTrue("약한 임펄스가 강한 흔들림을 깎으면 안 된다: $before → $after", after >= before * 0.3f)
    }
}
