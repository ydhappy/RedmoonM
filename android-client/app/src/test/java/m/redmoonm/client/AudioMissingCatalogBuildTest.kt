package m.redmoonm.client

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import m.redmoonm.client.audio.GameAudio
import m.redmoonm.client.audio.MusicDirector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLog

/**
 * **audio.json 을 지운 빌드**의 실행 시험(완료 조건 3).
 *
 * 이 시험은 assets 에 audio.json 이 **없을 때만** 실제로 검사한다. 있는 빌드에서는 건너뛴다
 * (같은 시험 파일로 두 빌드를 모두 통과시키기 위해서다).
 * 없을 때 기대: 카탈로그 없음 경고 정확히 1줄, 재생 요청·장면 전환·생명주기 호출이 전부 무해(크래시 0).
 */
@RunWith(RobolectricTestRunner::class)
class AudioMissingCatalogBuildTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun buildWithoutAudioJsonRunsSilently() {
        val hasCatalog = try {
            context.assets.open("audio/audio.json").use { true }
        } catch (e: Exception) {
            false
        }
        assumeFalse("audio.json 이 있는 빌드에서는 건너뜁니다", hasCatalog)

        ShadowLog.clear()
        val audio = GameAudio(context)
        audio.start()

        assertFalse(audio.catalog.loaded)
        assertEquals("audio.json 없음", audio.catalog.error)

        audio.playSfx("sfx-04-attack")
        audio.playSfx("sfx-08-ui-tap", 0.5f, 1.0f)
        audio.setScene(MusicDirector.Scene.TITLE)
        audio.setScene(MusicDirector.Scene.COMBAT)
        audio.onPause()
        audio.onResume()
        audio.onVolumesChanged()
        println("CLIENT-EVIDENCE audio.json 없는 빌드 · ${audio.diagnostics().replace("\n", " | ")}")
        audio.release()

        val warnings = ShadowLog.getLogs().filter { it.tag == "GameAudio" }
        val catalogWarnings = warnings.filter { it.msg.startsWith("Audio catalog missing") }
        assertEquals("경고 1줄이어야 한다: ${warnings.map { it.msg }}", 1, catalogWarnings.size)
        val errors = ShadowLog.getLogs().filter { it.type >= android.util.Log.ERROR && it.tag == "GameAudio" }
        assertTrue("오디오에서 오류 로그가 나왔다: ${errors.map { it.msg }}", errors.isEmpty())
    }
}
