package m.redmoonm.client

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import m.redmoonm.client.audio.GameAudio
import m.redmoonm.client.audio.MusicDirector
import m.redmoonm.client.audio.VolumeStore
import m.redmoonm.client.res.AssetSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLog
import java.nio.file.Files

/**
 * 오디오 카탈로그 실행 시험(안드로이드 런타임).
 *
 * 2026-12-09 예링 님 오디오 납품 후: audio.json 5곡 + SFX 27종이 **파일과 함께** 들어 있다.
 * ① 카탈로그가 전부 읽히고 ② 파일 누락 경고가 없고 ③ 없는 id·생명주기 호출이 조용히 무시되는지 본다.
 * (audio.json 자체가 없는 빌드는 [AudioMissingCatalogBuildTest] 가 맡는다.)
 */
@RunWith(RobolectricTestRunner::class)
class AudioSilentFallbackTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun catalogLoadsAndMissingFilesAreSkippedWithoutCrash() {
        ShadowLog.clear()
        val audio = GameAudio(context)
        audio.start()

        assertTrue("audio.json 을 읽지 못했습니다: ${audio.catalog.error}", audio.catalog.loaded)
        assertEquals(5, audio.catalog.bgm.size)
        assertEquals(27, audio.catalog.sfx.size)
        assertTrue("파일 누락 0 이어야 한다: ${audio.catalog.missing.map { it.id }}", audio.catalog.missing.isEmpty())

        val warnings = ShadowLog.getLogs().filter { it.tag == "GameAudio" && it.type == android.util.Log.WARN }
        assertEquals("경고 0줄이어야 한다: ${warnings.map { it.msg }}", 0, warnings.size)
        val info = ShadowLog.getLogs().filter { it.tag == "GameAudio" && it.msg.startsWith("오디오 ") }
        assertTrue("카탈로그 준비 로그: ${info.map { it.msg }}", info.isNotEmpty())
        println("AUDIO-LOG 정상카탈로그: ${info.first().msg}")

        // 없는 id 는 조용히 무시된다(크래시 금지).
        audio.playSfx("sfx-02-swing")
        audio.playSfx("sfx-06-levelup", 0.8f, 1.2f)
        audio.playSfx("없는-id")
        audio.setScene(MusicDirector.Scene.TITLE)
        audio.setScene(MusicDirector.Scene.VILLAGE)
        audio.onPause()
        audio.onResume()
        audio.release()

        assertTrue(audio.sounds.lastSkipReason != null)
    }

    @Test
    fun missingCatalogIsReportedOnce() {
        ShadowLog.clear()
        val empty = Files.createTempDirectory("no-audio").toFile()
        val audio = GameAudio(context, AssetSource.directory(empty))
        audio.start()
        audio.playSfx("sfx-04-attack")
        audio.setScene(MusicDirector.Scene.COMBAT)
        audio.onPause()
        audio.onResume()
        audio.release()

        assertFalse(audio.catalog.loaded)
        val warnings = ShadowLog.getLogs().filter { it.tag == "GameAudio" && it.type == android.util.Log.WARN }
        val catalogWarnings = warnings.filter { it.msg.startsWith("Audio catalog missing") }
        println("AUDIO-LOG 카탈로그없음: ${catalogWarnings.map { it.msg }}")
        assertEquals("카탈로그 없음 경고는 1줄: ${warnings.map { it.msg }}", 1, catalogWarnings.size)
    }

    @Test
    fun volumeSettingsPersistAndClamp() {
        val store = VolumeStore(context)
        store.muted = false
        store.master = 0.5f
        store.bgm = 0.4f
        store.sfx = 1.7f // 범위 초과 → 1.0 으로 잘린다
        assertEquals(0.5f, store.master, 0.001f)
        assertEquals(1.0f, store.sfx, 0.001f)
        assertEquals(0.2f, store.bgmGain(), 0.001f)

        val reopened = VolumeStore(context)
        assertEquals(0.5f, reopened.master, 0.001f)
        assertEquals("Master 50% · BGM 40% · SFX 100%", reopened.summary())

        reopened.muted = true
        assertEquals(0f, VolumeStore(context).bgmGain(), 0.001f)
    }

    @Test
    fun shippedAssetsDirectoryIsReadable() {
        // assets/audio/audio.json 이 APK 자산에 실제로 들어 있는지 확인(빌드 구성 검증).
        val exists = try {
            context.assets.open("audio/audio.json").use { it.readBytes().isNotEmpty() }
        } catch (e: Exception) {
            false
        }
        assertTrue("assets/audio/audio.json 이 APK 에 없습니다", exists)
        val art = context.assets.list("art")?.toList() ?: emptyList()
        assertTrue("assets/art 가 비어 있습니다: $art", art.isNotEmpty())
        val tile = context.assets.open("art/tiles/tiles-00.png").use { it.readBytes() }
        assertTrue("타일 PNG 가 비어 있습니다", tile.size > 100)
    }
}
