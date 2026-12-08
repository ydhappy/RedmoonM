package m.redmoonm.client

import m.redmoonm.client.audio.AudioCatalog
import m.redmoonm.client.audio.AudioCatalogLoader
import m.redmoonm.client.audio.VolumeStore
import m.redmoonm.client.res.AssetSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 오디오 카탈로그 시험(무음 폴백 준비).
 *
 * - audio.json 이 있고 파일이 없으면: 항목은 읽히고 `missing` 으로 표시된다(재생 요청은 no-op).
 * - audio.json 이 없으면: 로드 실패 상태가 되고 모든 재생이 no-op 이 된다(크래시 금지).
 */
class AudioCatalogTest {

    private fun tempWith(vararg files: Pair<String, String>): File {
        val dir = Files.createTempDirectory("audio-test").toFile()
        for ((path, content) in files) {
            val file = File(dir, path)
            file.parentFile?.mkdirs()
            file.writeText(content)
        }
        return dir
    }

    private val catalogJson = """
        {
          "version": 1,
          "bgm": [ {"id": "bgm-01-title", "file": "bgm/bgm-01-title.ogg", "loop": true} ],
          "sfx": [
            {"id": "sfx-01-step-dirt", "file": "sfx/sfx-01-step-dirt-01.ogg"},
            {"id": "sfx-04-attack", "file": "sfx/sfx-04-attack.ogg"}
          ]
        }
    """.trimIndent()

    @Test
    fun missingAudioJsonMeansSilentMode() {
        val source = AssetSource.directory(tempWith())
        val catalog = AudioCatalogLoader.load(source)
        assertFalse(catalog.loaded)
        assertEquals("audio.json 없음", catalog.error)
        assertTrue(catalog.entries.isEmpty())
        assertTrue(catalog.playable("sfx-04-attack") == null)
        assertTrue(catalog.summary().contains("무음"))
    }

    @Test
    fun entriesWhoseFilesAreAbsentAreMarkedMissing() {
        val source = AssetSource.directory(tempWith(AudioCatalog.PATH to catalogJson))
        val catalog = AudioCatalogLoader.load(source)
        assertTrue(catalog.loaded)
        assertEquals(3, catalog.entries.size)
        assertEquals(3, catalog.missing.size)
        assertTrue(catalog.entries.values.all { it.missing })
        assertEquals(1, catalog.bgm.size)
        assertEquals(2, catalog.sfx.size)
        assertTrue(catalog.playable("sfx-04-attack") == null)
        assertTrue(catalog.summary().contains("3종 파일 없음"))
    }

    @Test
    fun entryWithFileBecomesPlayable() {
        val source = AssetSource.directory(
            tempWith(
                AudioCatalog.PATH to catalogJson,
                "audio/sfx/sfx-04-attack.ogg" to "not-really-ogg",
            ),
        )
        val catalog = AudioCatalogLoader.load(source)
        assertEquals(2, catalog.missing.size)
        val entry = catalog.playable("sfx-04-attack")
        assertTrue(entry != null)
        assertEquals(false, entry!!.loop)
        assertEquals("audio/sfx/sfx-04-attack.ogg", entry.file)
    }

    @Test
    fun brokenJsonIsReportedNotThrown() {
        val source = AssetSource.directory(tempWith(AudioCatalog.PATH to "{ this is not json"))
        val catalog = AudioCatalogLoader.load(source)
        assertFalse(catalog.loaded)
        assertTrue(catalog.error!!.startsWith("audio.json 해석 실패"))
    }

    @Test
    fun shippedCatalogListsPlannedAssets() {
        val assets = listOf(File("src/main/assets"), File("app/src/main/assets")).first { it.isDirectory }
        val catalog = AudioCatalogLoader.load(AssetSource.directory(assets))
        assertTrue(catalog.loaded)
        assertEquals(5, catalog.bgm.size)
        assertEquals(27, catalog.sfx.size)
        // 2026-12-09 예링 님 오디오 납품 완료 — 파일이 전부 있어 missing 은 0 이다.
        assertEquals(0, catalog.missing.size)
        assertEquals(82, catalog.sfx.sumOf { it.playableFiles().size })
    }
}
