package m.redmoonm.client.update

import java.io.File
import java.security.MessageDigest

/** 버전 비교 규칙: versionCode(정수)만 본다. versionName 은 표시용이다. */
object VersionPolicy {

    fun isNewer(remoteCode: Int): Boolean = remoteCode > 0

    fun isNewer(remoteCode: Int, currentCode: Int): Boolean = remoteCode > currentCode

    /**
     * "1.0.12" 처럼 점으로 나눈 이름 비교(참고용). 정수부만 앞에서부터 비교하고,
     * 숫자가 아닌 조각은 0으로 본다.
     */
    fun compareNames(left: String, right: String): Int {
        val a = left.split('.').map { it.toIntOrNull() ?: 0 }
        val b = right.split('.').map { it.toIntOrNull() ?: 0 }
        val size = maxOf(a.size, b.size)
        for (i in 0 until size) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x.compareTo(y)
        }
        return 0
    }
}

/** sha256 계산/대조. APK 무결성 검사에 쓴다. */
object Sha256 {

    fun hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(((b.toInt() and 0xFF) + 0x100).toString(16).substring(1))
        }
        return sb.toString()
    }

    fun hexOf(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        val bytes = digest.digest()
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            sb.append(((b.toInt() and 0xFF) + 0x100).toString(16).substring(1))
        }
        return sb.toString()
    }

    fun matches(file: File, expectedHex: String): Boolean =
        hexOf(file).equals(UpdateManifest.normalizeHex(expectedHex), ignoreCase = true)
}
