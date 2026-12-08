package m.redmoonm.client

import m.redmoonm.client.res.ArtAudit
import m.redmoonm.client.res.ArtCatalogLoader
import m.redmoonm.client.res.AssetSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 아트 카탈로그·해시 검증 시험(CL-09).
 *
 * assets/art 를 실제로 읽어 (1) 정상이면 통과, (2) 파일을 지우면 누락, (3) 바이트를 바꾸면 해시 불일치로
 * 잡히는지 본다. 검증은 전부 [AssetSource] 를 통해 이뤄지므로 기기 없이 그대로 시험된다.
 */
class ArtAuditTest {

    private fun assetsDir(): File {
        val candidates = listOf(File("src/main/assets"), File("app/src/main/assets"))
        return candidates.firstOrNull { it.isDirectory }
            ?: error("assets 디렉터리를 찾지 못했습니다: ${File(".").absolutePath}")
    }

    @Test
    fun realAssetsPassVerification() {
        val source = AssetSource.directory(assetsDir())
        val catalog = ArtCatalogLoader.load(source)
        assertNotNull("카탈로그 로드 실패: ${catalog.error}", catalog.entries)
        assertTrue(catalog.total >= 80)

        val report = ArtAudit(source, expectedVersion = 1).run(catalog)
        assertTrue("검증 실패: ${report.detail()}", report.ok)
        assertEquals(0, report.missing.size)
        assertEquals(0, report.mismatched.size)
        assertEquals(82, report.checked)
        println("ART-LOG 정상: ${report.summary()} (${report.elapsedMs}ms)")
        assertTrue(report.summary(), report.summary().startsWith("아트 검증 OK"))
    }

    @Test
    fun missingFileIsReported() {
        val temp = Files.createTempDirectory("art-missing").toFile()
        copyAssets(assetsDir(), temp)
        val victim = File(temp, "art/tiles/tiles-03.png")
        assertTrue(victim.delete())

        val source = AssetSource.directory(temp)
        val report = ArtAudit(source, expectedVersion = 1).run(ArtCatalogLoader.load(source))
        assertFalse(report.ok)
        assertEquals(listOf("art/tiles/tiles-03.png"), report.missing)
        println("ART-LOG 손상(누락): ${report.summary()} · detail=${report.detail().replace("\n", " / ")}")
        assertTrue(report.summary().contains("누락 1"))
    }

    @Test
    fun corruptedBytesAreReportedAsHashMismatch() {
        val temp = Files.createTempDirectory("art-corrupt").toFile()
        copyAssets(assetsDir(), temp)
        val victim = File(temp, "art/items/items-02.png")
        val bytes = victim.readBytes()
        bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 0xFF).toByte()
        victim.writeBytes(bytes)

        val source = AssetSource.directory(temp)
        val report = ArtAudit(source, expectedVersion = 1).run(ArtCatalogLoader.load(source))
        assertFalse(report.ok)
        assertEquals(listOf("art/items/items-02.png"), report.mismatched)
        println("ART-LOG 손상(변조): ${report.summary()} · detail=${report.detail().replace("\n", " / ")}")
        assertTrue(report.summary().contains("해시 불일치 1"))
    }

    @Test
    fun catalogVersionMismatchIsReported() {
        val source = AssetSource.directory(assetsDir())
        val catalog = ArtCatalogLoader.load(source)
        assertEquals(1, catalog.version)
        val report = ArtAudit(source, expectedVersion = 2).run(catalog)
        assertFalse(report.ok)
        assertTrue(report.versionMismatch)
        println("ART-LOG 버전 불일치: ${report.summary()}")
        assertTrue(report.summary().contains("카탈로그 v1"))
    }

    @Test
    fun missingAtlasIsReportedWithoutCrash() {
        val empty = Files.createTempDirectory("art-empty").toFile()
        val source = AssetSource.directory(empty)
        val catalog = ArtCatalogLoader.load(source)
        assertEquals("atlas.json 없음", catalog.error)
        val report = ArtAudit(source, expectedVersion = 1).run(catalog)
        assertFalse(report.ok)
        println("ART-LOG 카탈로그 없음: ${report.summary()}")
        assertTrue(report.summary().contains("아트 카탈로그를 읽지 못했습니다"))
    }

    private fun copyAssets(from: File, to: File) {
        from.walkTopDown().filter { it.isFile }.forEach { file ->
            val target = File(to, file.relativeTo(from).path)
            target.parentFile?.mkdirs()
            file.copyTo(target, overwrite = true)
        }
    }
}
