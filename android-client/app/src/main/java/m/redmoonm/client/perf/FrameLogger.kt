package m.redmoonm.client.perf

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import java.io.File
import org.json.JSONObject

/**
 * 프레임·메모리·발열 추정 로거(CL-10).
 *
 * - UI 스레드: [Choreographer] 프레임 콜백으로 프레임 간격을 잰다(앱이 그리는 화면의 체감).
 * - 렌더 스레드: SurfaceView 루프가 [onRenderFrame] 으로 자기 프레임 시각을 넘겨 준다.
 * - 10초마다 logcat 한 줄 + `filesDir/metrics/frames.json` 갱신(기기에서 꺼내 볼 수 있게).
 * - 배터리 온도는 `ACTION_BATTERY_CHANGED` 의 `EXTRA_TEMPERATURE` 로 읽는다. 읽을 수 없으면
 *   "미측정"이라고 그대로 적는다 — 추측값을 측정값처럼 쓰지 않는다.
 */
class FrameLogger(
    context: Context,
    private val uiStats: FrameStats = FrameStats(),
    private val renderStats: FrameStats = FrameStats(),
) : Choreographer.FrameCallback {

    private val app = context.applicationContext
    private val choreographer = Choreographer.getInstance()
    private val activityManager = app.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager

    private var running = false
    private var lastFrameNanos = 0L
    private var lastReportAtMs = 0L
    private var startedAtMs = 0L
    private var baselineAvgFps = 0f
    private var reportCount = 0

    /** 진단 화면·보고용 마지막 리포트. */
    @Volatile
    var lastReport: String = "미측정"
        private set

    fun start() {
        if (running) return
        running = true
        lastFrameNanos = 0L
        startedAtMs = SystemClock.elapsedRealtime()
        lastReportAtMs = startedAtMs
        baselineAvgFps = 0f
        reportCount = 0
        uiStats.reset()
        renderStats.reset()
        choreographer.postFrameCallback(this)
        Log.i(TAG, "PERF 시작 · 기준 ${SystemClock.elapsedRealtime()}ms")
    }

    fun stop() {
        if (!running) return
        running = false
        choreographer.removeFrameCallback(this)
        Log.i(TAG, "PERF 종료 · ui ${uiStats.snapshot().line()} · render ${renderStats.snapshot().line()}")
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        if (lastFrameNanos > 0L) {
            val intervalMs = (frameTimeNanos - lastFrameNanos) / 1_000_000f
            uiStats.onFrameInterval(intervalMs)
        }
        lastFrameNanos = frameTimeNanos
        maybeReport()
        choreographer.postFrameCallback(this)
    }

    /** 렌더 스레드에서 프레임을 마친 직후 호출한다(스레드 안전: 마지막 시각만 원자적으로 읽는다). */
    @Volatile
    private var lastRenderNanos = 0L

    fun onRenderFrame(frameNanos: Long) {
        val previous = lastRenderNanos
        lastRenderNanos = frameNanos
        if (previous > 0L && frameNanos > previous) {
            renderStats.onFrameInterval((frameNanos - previous) / 1_000_000f)
        }
    }

    private fun maybeReport() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastReportAtMs < REPORT_INTERVAL_MS) return
        lastReportAtMs = now
        reportCount++
        val ui = uiStats.snapshot()
        if (baselineAvgFps == 0f && ui.frames > 0) baselineAvgFps = ui.avgFps
        val memory = memoryLine()
        val thermal = thermalLine(now)
        val line = "PERF t=${(now - startedAtMs) / 1000}s ui[${ui.line()}] render[${renderStats.snapshot().line()}] " +
            "mem[$memory] thermal[$thermal]"
        Log.i(TAG, line)
        lastReport = "ui[${ui.line()}]\nrender[${renderStats.snapshot().line()}]\n$memory\n$thermal"
        writeMetrics(ui, memory, now)
    }

    private fun memoryLine(): String {
        val runtime = Runtime.getRuntime()
        val usedMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024)
        val maxMb = runtime.maxMemory() / (1024 * 1024)
        val info = ActivityManager.MemoryInfo()
        val system = if (activityManager != null) {
            try {
                activityManager.getMemoryInfo(info)
                "systemAvail=${info.availMem / (1024 * 1024)}MB low=${info.lowMemory}"
            } catch (e: Exception) {
                "systemAvail=미측정"
            }
        } else {
            "systemAvail=미측정"
        }
        return "heap=${usedMb}MB/${maxMb}MB $system"
    }

    /** 배터리 온도는 기기에서만 읽힌다. 없으면 미측정으로 남긴다. */
    private fun thermalLine(elapsedMs: Long): String {
        val temperature = batteryTemperatureC()
        val ui = uiStats.snapshot()
        val drift = if (baselineAvgFps > 0f && ui.avgFps > 0f) ui.avgFps - baselineAvgFps else 0f
        val estimate = when {
            temperature == null -> "미측정(배터리 온도 없음)"
            elapsedMs < 60_000 -> "초기(측정 중)"
            drift < -6f -> "발열 의심(평균 fps ${String.format("%.1f", drift)} 감소)"
            else -> "안정(평균 fps 변화 ${String.format("%.1f", drift)})"
        }
        val tempText = temperature?.let { String.format("%.1f℃", it) } ?: "미측정"
        return "battery=$tempText · $estimate"
    }

    private fun batteryTemperatureC(): Float? = try {
        val intent: Intent? = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val tenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        if (tenths == Int.MIN_VALUE) null else tenths / 10f
    } catch (e: Exception) {
        null
    }

    private fun writeMetrics(ui: FrameStats.Snapshot, memory: String, nowMs: Long) {
        try {
            val dir = File(app.filesDir, "metrics").apply { mkdirs() }
            val json = JSONObject()
                .put("elapsedSeconds", (nowMs - startedAtMs) / 1000)
                .put("reports", reportCount)
                .put("uiFrames", ui.frames)
                .put("uiAvgFps", ui.avgFps.toDouble())
                .put("uiP50Ms", ui.p50Ms.toDouble())
                .put("uiP99Ms", ui.p99Ms.toDouble())
                .put("uiOnePercentLowFps", ui.onePercentLowFps.toDouble())
                .put("uiMaxMs", ui.maxMs.toDouble())
                .put("uiJankPercent", ui.jankPercent.toDouble())
                .put("renderFrames", renderStats.count)
                .put("memory", memory)
            File(dir, "frames.json").writeText(json.toString())
        } catch (e: Exception) {
            Log.w(TAG, "성능 지표 파일 기록 실패: ${e.javaClass.simpleName} ${e.message}")
        }
    }

    /** 지표 파일 경로(보고·adb pull 용). */
    fun metricsFile(): File = File(app.filesDir, "metrics/frames.json")

    companion object {
        private const val TAG = "FrameLogger"
        private const val REPORT_INTERVAL_MS = 10_000L
    }
}
