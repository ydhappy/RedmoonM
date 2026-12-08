package m.redmoonm.client

import m.redmoonm.client.update.ManifestFormatException
import m.redmoonm.client.update.Sha256
import m.redmoonm.client.update.UpdateManifest
import m.redmoonm.client.update.VersionPolicy
import m.redmoonm.client.util.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 업데이트 판단 로직(순수 Kotlin 부분) 단위 테스트. */
class UpdateLogicTest {

    private val validManifest = """
        {
          "schema": 1,
          "app": "RedmoonM",
          "package": "m.redmoonm.client",
          "releaseTag": "android-v1",
          "versionCode": 42,
          "versionName": "1.0.42",
          "minSdk": 26,
          "sha256": "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
          "size": 1234567,
          "signingCertSha256": "078D913C981439F3F855E799C88A4F72E8DEEBF7A265B947DAC0D5AEAC680C1C",
          "apkUrl": "https://github.com/ydhappy/RedmoonM/releases/download/android-v1/RedmoonM-client.apk",
          "notes": "빌드 #42",
          "publishedAt": "2026-12-08T10:00:00Z"
        }
    """.trimIndent()

    @Test
    fun parsesManifestAndNormalizesCertFingerprint() {
        val manifest = UpdateManifest.parse(validManifest)
        assertEquals(42, manifest.versionCode)
        assertEquals("1.0.42", manifest.versionName)
        assertEquals("m.redmoonm.client", manifest.packageName)
        assertEquals("android-v1", manifest.releaseTag)
        assertEquals(
            "078d913c981439f3f855e799c88a4f72e8deebf7a265b947dac0d5aeac680c1c",
            manifest.signingCertSha256,
        )
        assertEquals(64, manifest.sha256.length)
    }

    @Test
    fun rejectsManifestWithoutFingerprint() {
        val json = validManifest.replace(
            "\"signingCertSha256\": \"078D913C981439F3F855E799C88A4F72E8DEEBF7A265B947DAC0D5AEAC680C1C\"",
            "\"signingCertSha256\": \"\"",
        )
        try {
            UpdateManifest.parse(json)
            throw AssertionError("서명 지문이 없으면 거부해야 합니다")
        } catch (_: ManifestFormatException) {
            // 기대대로
        }
    }

    @Test
    fun rejectsNonHttpsApkUrl() {
        val json = validManifest.replace("https://github.com", "http://github.com")
        try {
            UpdateManifest.parse(json)
            throw AssertionError("http 주소는 거부해야 합니다")
        } catch (_: ManifestFormatException) {
            // 기대대로
        }
    }

    @Test
    fun versionComparisons() {
        assertTrue(VersionPolicy.isNewer(43, 42))
        assertFalse(VersionPolicy.isNewer(42, 42))
        assertFalse(VersionPolicy.isNewer(41, 42))
        assertTrue(VersionPolicy.isNewer(1, 0))
        assertEquals(1, VersionPolicy.compareNames("1.0.10", "1.0.9"))
        assertEquals(-1, VersionPolicy.compareNames("1.0.9", "1.0.10"))
        assertEquals(0, VersionPolicy.compareNames("1.0", "1.0.0"))
    }

    @Test
    fun sha256MatchesKnownValue() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Sha256.hex("abc".toByteArray(Charsets.UTF_8)),
        )
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            Sha256.hex(ByteArray(0)),
        )
    }

    @Test
    fun serverUrlNormalization() {
        // 스킴이 없으면 ws:// 로 본다(설계서 07 §2.3)
        assertEquals(
            "ws://game-production-fce22038.up.railway.app/ws",
            Prefs.normalizeUrl("game-production-fce22038.up.railway.app"),
        )
        assertEquals("ws://10.0.2.2:5556/ws", Prefs.normalizeUrl("10.0.2.2:5556"))
        assertEquals("wss://host.example/ws", Prefs.normalizeUrl("https://host.example"))
        assertEquals("ws://host.example:5556/ws", Prefs.normalizeUrl("http://host.example:5556"))
        assertEquals("wss://host.example/ws", Prefs.normalizeUrl("wss://host.example/"))
        assertEquals("ws://host.example/game", Prefs.normalizeUrl("ws://host.example/game"))
        assertEquals(
            "wss://game-production-fce22038.up.railway.app/ws",
            Prefs.normalizeUrl("wss://game-production-fce22038.up.railway.app/ws"),
        )
    }
}
