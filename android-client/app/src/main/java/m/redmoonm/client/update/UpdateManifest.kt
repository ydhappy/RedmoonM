package m.redmoonm.client.update

import org.json.JSONObject

/**
 * 릴리스 `android-v1` 에 첨부하는 update.json 의 스키마.
 * 서버·도구가 만들고 앱이 읽는다. 필드 정의는 docs/09-앱-업데이트.md 와 같다.
 */
data class UpdateManifestData(
    val schema: Int,
    val app: String,
    val packageName: String,
    val releaseTag: String,
    val versionCode: Int,
    val versionName: String,
    val minSdk: Int,
    val sha256: String,
    val size: Long,
    val signingCertSha256: String,
    val apkUrl: String,
    val notes: String,
    val publishedAt: String,
)

object UpdateManifest {

    const val SCHEMA = 1

    /**
     * update.json 문자열을 파싱한다. 필수 필드가 없거나 형식이 틀리면 [ManifestFormatException].
     * (비어 있는 서명 지문은 위조 방지에 쓸 수 없으므로 허용하지 않는다.)
     */
    fun parse(json: String): UpdateManifestData {
        val root = try {
            JSONObject(json)
        } catch (e: Exception) {
            throw ManifestFormatException("update.json 형식이 올바르지 않습니다: ${e.message}")
        }
        val versionCode = root.optInt("versionCode", -1)
        if (versionCode <= 0) throw ManifestFormatException("versionCode 가 없습니다")
        val versionName = root.optString("versionName", "")
        if (versionName.isBlank()) throw ManifestFormatException("versionName 이 없습니다")
        val apkUrl = root.optString("apkUrl", "")
        if (!apkUrl.startsWith("https://")) throw ManifestFormatException("apkUrl 은 https 여야 합니다")
        val sha256 = normalizeHex(root.optString("sha256", ""))
        if (sha256.length != 64) throw ManifestFormatException("sha256 이 올바르지 않습니다")
        val cert = normalizeHex(root.optString("signingCertSha256", ""))
        if (cert.length != 64) throw ManifestFormatException("signingCertSha256 이 올바르지 않습니다")

        return UpdateManifestData(
            schema = root.optInt("schema", SCHEMA),
            app = root.optString("app", "RedmoonM"),
            packageName = root.optString("package", ""),
            releaseTag = root.optString("releaseTag", ""),
            versionCode = versionCode,
            versionName = versionName,
            minSdk = root.optInt("minSdk", 0),
            sha256 = sha256,
            size = root.optLong("size", 0L),
            signingCertSha256 = cert,
            apkUrl = apkUrl,
            notes = root.optString("notes", ""),
            publishedAt = root.optString("publishedAt", ""),
        )
    }

    /** 대소문자·콜론·공백을 지운 소문자 hex. */
    fun normalizeHex(value: String): String =
        value.replace(":", "").replace(" ", "").trim().lowercase()
}

class ManifestFormatException(message: String) : Exception(message)
