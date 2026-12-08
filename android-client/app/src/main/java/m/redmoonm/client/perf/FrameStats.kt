package m.redmoonm.client.perf

import kotlin.math.max

/**
 * 프레임 시간 분포(CL-10).
 *
 * 게임에서 "평균 fps" 만 보면 순간 멈춤을 놓친다. 그래서 p50·p99 와 **1% low**(가장 느린 1% 프레임의
 * 평균에서 환산한 fps)를 함께 낸다. 값이 나쁜 쪽은 1% low 다.
 *
 * 이 클래스는 Android 에 의존하지 않는다 — 기기 없이 분포 계산을 시험할 수 있다.
 * 입력은 프레임 사이 간격(ms)이다.
 */
class FrameStats(private val capacity: Int = 14_400) { // 60fps × 4분

    private val frames = FloatArray(capacity)
    private var size = 0
    private var index = 0

    val count: Int get() = size

    fun onFrameInterval(ms: Float) {
        if (ms <= 0f || ms > 10_000f) return
        frames[index] = ms
        index = (index + 1) % capacity
        if (size < capacity) size++
    }

    fun reset() {
        size = 0
        index = 0
    }

    fun snapshot(): Snapshot {
        if (size == 0) return Snapshot.empty()
        val copy = FloatArray(size) { frames[it] }
        copy.sort()
        val p50 = percentile(copy, 0.50f)
        val p99 = percentile(copy, 0.99f)
        val worst = (size / 100).coerceAtLeast(1)
        var sumWorst = 0f
        for (i in 0 until worst) sumWorst += copy[size - 1 - i]
        val onePercentLowFps = if (sumWorst <= 0f) 0f else 1000f / (sumWorst / worst)
        var sum = 0f
        for (value in copy) sum += value
        val avgMs = sum / size
        val janky = copy.count { it > 16.7f * 1.5f }
        return Snapshot(
            frames = size,
            avgFps = if (avgMs <= 0f) 0f else 1000f / avgMs,
            p50Ms = p50,
            p99Ms = p99,
            onePercentLowFps = onePercentLowFps,
            maxMs = copy[size - 1],
            jankPercent = janky * 100f / size,
        )
    }

    private fun percentile(sorted: FloatArray, fraction: Float): Float {
        if (sorted.isEmpty()) return 0f
        val position = ((sorted.size - 1) * fraction).toInt().coerceIn(0, sorted.size - 1)
        return sorted[position]
    }

    data class Snapshot(
        val frames: Int,
        val avgFps: Float,
        val p50Ms: Float,
        val p99Ms: Float,
        val onePercentLowFps: Float,
        val maxMs: Float,
        val jankPercent: Float,
    ) {
        fun line(): String =
            "frames=$frames avgFps=${fmt(avgFps)} p50=${fmt(p50Ms)}ms p99=${fmt(p99Ms)}ms " +
                "1%low=${fmt(onePercentLowFps)}fps max=${fmt(maxMs)}ms jank=${fmt(jankPercent)}%"

        companion object {
            fun empty() = Snapshot(0, 0f, 0f, 0f, 0f, 0f, 0f)
            private fun fmt(value: Float): String = String.format("%.1f", value)
        }
    }

    companion object {
        /** 60Hz 기준 목표 프레임 시간. */
        const val TARGET_FRAME_MS = 16.666f

        /** 30fps 미만 프레임 비율(끊김 체감 지표). */
        fun stutterPercent(snapshot: Snapshot): Float =
            if (snapshot.frames == 0) 0f else max(0f, 100f - snapshot.avgFps * 100f / 60f)
    }
}
