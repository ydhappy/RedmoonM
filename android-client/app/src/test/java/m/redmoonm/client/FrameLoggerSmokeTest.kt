package m.redmoonm.client

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import m.redmoonm.client.perf.FrameLogger
import m.redmoonm.client.perf.FrameStats
import m.redmoonm.client.ui.GameActivity
import m.redmoonm.client.util.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

/**
 * 성능 로거 연결 시험(CL-10) — 숫자가 아니라 **크래시 없이 돌아가는지**만 본다.
 *
 * 실제 프레임 분포는 기기에서만 잴 수 있다. 여기서 나오는 수치는 시험 환경(JVM)의 값이라
 * 기기 성능 근거로 쓰지 않는다(보고에도 미측정으로 적는다).
 */
@RunWith(RobolectricTestRunner::class)
class FrameLoggerSmokeTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun startStopAndRenderFeedDoNotCrash() {
        val logger = FrameLogger(context)
        logger.start()
        repeat(20) { logger.onRenderFrame(it * 16_000_000L) }
        // Choreographer 콜백은 스스로 다시 예약하므로 idle() 을 돌리면 끝나지 않는다.
        // 여기서는 시작·정지·렌더 피드가 예외 없이 지나가는지만 본다.
        logger.stop()
        logger.stop() // 두 번 멈춰도 문제 없음
        assertTrue(logger.metricsFile().path.isNotEmpty())
    }

    @Test
    fun renderIntervalsBecomeNumbers() {
        val stats = FrameStats()
        val logger = FrameLogger(context, renderStats = stats)
        repeat(120) { logger.onRenderFrame((it + 1) * 16_000_000L) }
        // 첫 프레임은 기준점이라 간격을 만들지 않는다.
        assertEquals("frames=${stats.count} p50=${stats.snapshot().p50Ms}", 119, stats.count)
        val snapshot = stats.snapshot()
        assertTrue("p50=${snapshot.p50Ms}", snapshot.p50Ms in 15f..17f)
    }
}

/**
 * 배선 구성요소 스모크: 오디오 파사드와 네트워크 감시가 액티비티 없이도 예외 없이 뜨고 내려가는지.
 * (GameActivity 자체를 Robolectric 으로 띄우는 시험은 이 환경에서 테스트 실행기가 멈춰 제외했다.)
 */
@RunWith(RobolectricTestRunner::class)
class WiringComponentsSmokeTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun audioAndNetworkMonitorStartAndStop() {
        val audio = m.redmoonm.client.audio.GameAudio(context)
        audio.start()
        audio.onPause()
        audio.onResume()
        audio.setScene(m.redmoonm.client.audio.MusicDirector.Scene.FIELD)
        audio.playSfx("sfx-08-ui-tap")
        audio.release()

        var changes = 0
        val monitor = m.redmoonm.client.net.NetworkMonitor(
            context,
            object : m.redmoonm.client.net.NetworkMonitor.Listener {
                override fun onLinkChanged(
                    from: m.redmoonm.client.net.NetworkMonitor.LinkKind,
                    to: m.redmoonm.client.net.NetworkMonitor.LinkKind,
                ) {
                    changes++
                }
            },
        )
        monitor.start()
        monitor.stop()
        assertEquals(0, changes)
    }
}
