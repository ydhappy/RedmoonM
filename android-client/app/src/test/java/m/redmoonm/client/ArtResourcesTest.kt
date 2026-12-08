package m.redmoonm.client

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import m.redmoonm.client.res.ArtCatalogLoader
import m.redmoonm.client.res.ArtEntry
import m.redmoonm.client.res.ArtResources
import m.redmoonm.client.res.AssetSource
import m.redmoonm.client.res.SpriteStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.file.Files

/**
 * 리소스 로딩·폴백 시험(CL-09, 안드로이드 런타임).
 *
 * APK 자산에서 카탈로그를 읽고 해시를 검증하며, 정상 스프라이트는 디코드되고
 * 손상/누락 스프라이트는 **실루엣**으로 대체되는지 본다(회색 사각형 아님).
 */
@RunWith(RobolectricTestRunner::class)
class ArtResourcesTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun apkAssetsPassAuditAndSpritesDecode() {
        val report = ArtResources.load(context, force = true)
        assertTrue("검증 실패: ${report.detail()}", report.ok)
        assertEquals(82, report.checked)
        val sprites = ArtResources.sprites
        assertNotNull("SpriteStore 가 만들어지지 않았다", sprites)
        val catalog = ArtResources.catalog!!
        val entry = catalog.entries.first { it.file.endsWith("tiles-00.png") }
        val bitmap = ArtResources.sprites!!.verifiedBitmap(entry)
        assertNotNull("타일 디코드 실패: ${entry.file}", bitmap)
        assertEquals(32, bitmap!!.width)
        assertEquals(32, bitmap.height)
        println("CLIENT-EVIDENCE art audit OK · ${report.summary()} · ${report.elapsedMs}ms · sprites=${sprites!!.catalogSize()}")
    }

    @Test
    fun missingSpriteFallsBackToSilhouette() {
        val source = AssetSource.directory(Files.createTempDirectory("empty-art").toFile())
        val store = SpriteStore(source, ArtCatalogLoader.load(source))
        val entry = ArtEntry("chars", "art/chars/chars-99.png", 32, 48, null)
        val bitmap = store.bitmapOrSilhouette(entry)
        assertEquals(32, bitmap.width)
        assertEquals(48, bitmap.height)
        // 실루엣은 반투명 어두운 채움 + 금색 테두리 — 완전 투명이 아니다.
        val pixel = bitmap.getPixel(16, 24)
        assertTrue("실루엣이 비어 있다", android.graphics.Color.alpha(pixel) > 0)
    }

    @Test
    fun corruptedSpriteIsRejectedAndReplaced() {
        val dir = Files.createTempDirectory("corrupt-art").toFile()
        val file = java.io.File(dir, "art/chars/chars-00.png")
        file.parentFile!!.mkdirs()
        // 실제 PNG 바이트를 넣되 카탈로그의 해시는 일부러 다르게 둔다.
        val real = java.io.File(
            listOf("src/main/assets", "app/src/main/assets").first { java.io.File(it).isDirectory },
            "art/chars/chars-00.png",
        )
        file.writeBytes(real.readBytes())
        val source = AssetSource.directory(dir)
        val store = SpriteStore(source, ArtCatalogLoader.load(source))
        // 정본 아트는 80×120(성능 개선에서 2배 표시 기준으로 올렸다). 예전 32×48 이 아니다.
        val entry = ArtEntry("chars", "art/chars/chars-00.png", 80, 120, "0".repeat(64))
        // 해시가 다르므로 검증 경로는 거부한다 → 그리는 쪽은 실루엣을 쓴다.
        assertNull(store.verifiedBitmap(entry))
        val replacement = store.bitmapOrSilhouette(entry)
        assertEquals(80, replacement.width)
        assertEquals(120, replacement.height)
    }

    @Test
    fun emptySpriteFileYieldsSilhouetteNotCrash() {
        val dir = Files.createTempDirectory("empty-sprite").toFile()
        val file = java.io.File(dir, "art/chars/chars-01.png")
        file.parentFile!!.mkdirs()
        file.writeBytes(ByteArray(0))
        val source = AssetSource.directory(dir)
        val store = SpriteStore(source, ArtCatalogLoader.load(source))
        val entry = ArtEntry("chars", "art/chars/chars-01.png", 24, 40, null)
        // 빈 파일: 실제 기기 BitmapFactory 는 null → 실루엣. Robolectric 기본 그래픽 구현은 더미
        // 비트맵(100x100)을 돌려주므로 크기까지 단정하지 않고 "예외 없이 그릴 수 있는 비트맵"만 확인한다.
        val replacement = store.bitmapOrSilhouette(entry)
        assertTrue(replacement.width > 0 && replacement.height > 0)
    }
}
