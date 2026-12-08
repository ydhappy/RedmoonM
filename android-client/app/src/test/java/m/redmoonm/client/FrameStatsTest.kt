package m.redmoonm.client

import m.redmoonm.client.perf.FrameStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 프레임 분포 계산 시험(CL-10).
 *
 * 기기 없이 계산이 맞는지만 본다(기기 실측은 별도 항목이며 이 시험이 대신하지 않는다).
 */
class FrameStatsTest {

    @Test
    fun emptyWindowHasNoNumbers() {
        val snapshot = FrameStats().snapshot()
        assertEquals(0, snapshot.frames)
        assertEquals(0f, snapshot.avgFps, 0.01f)
    }

    @Test
    fun stableSixtyFpsGivesSixty() {
        val stats = FrameStats()
        repeat(600) { stats.onFrameInterval(16.666f) }
        val snapshot = stats.snapshot()
        assertEquals(600, snapshot.frames)
        assertEquals(60f, snapshot.avgFps, 0.2f)
        assertEquals(60f, snapshot.onePercentLowFps, 0.2f)
        assertTrue("p99=${snapshot.p99Ms}", snapshot.p99Ms in 16.0f..17.0f)
        assertEquals(0f, snapshot.jankPercent, 0.01f)
    }

    @Test
    fun onePercentLowReflectsStutterNotAverage() {
        val stats = FrameStats()
        // 99% 는 60fps, 1% 는 100ms 멈춤 → 평균은 60fps 근처지만 1% low 는 10fps.
        repeat(990) { stats.onFrameInterval(16.666f) }
        repeat(10) { stats.onFrameInterval(100f) }
        val snapshot = stats.snapshot()
        assertTrue("평균 ${snapshot.avgFps}", snapshot.avgFps > 45f)
        assertEquals(10f, snapshot.onePercentLowFps, 0.5f)
        assertEquals(100f, snapshot.maxMs, 0.1f)
        assertEquals(1000, snapshot.frames)
    }

    @Test
    fun percentilesFollowSortedDistribution() {
        val stats = FrameStats()
        for (ms in 1..100) stats.onFrameInterval(ms.toFloat())
        val snapshot = stats.snapshot()
        assertEquals(50f, snapshot.p50Ms, 1.0f)
        assertEquals(99f, snapshot.p99Ms, 1.0f)
    }

    @Test
    fun invalidIntervalsAreIgnored() {
        val stats = FrameStats()
        stats.onFrameInterval(0f)
        stats.onFrameInterval(-5f)
        stats.onFrameInterval(99_999f)
        assertEquals(0, stats.count)
    }

    @Test
    fun ringBufferKeepsLatestFrames() {
        val stats = FrameStats(capacity = 10)
        repeat(25) { stats.onFrameInterval((it + 1).toFloat()) }
        assertEquals(10, stats.count)
        // 마지막 10개는 16..25 → p50 은 그 중간값 근처
        assertEquals(20f, stats.snapshot().p50Ms, 1.0f)
    }
}
