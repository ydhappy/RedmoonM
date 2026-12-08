package m.redmoonm.client.res

import java.security.MessageDigest

/**
 * 아트 카탈로그 검증 결과(CL-09).
 *
 * 화면에 그대로 보여 줄 수 있는 한국어 요약([summary])과, 진단 화면에 쓰는 수치를 함께 담는다.
 * "정상"은 파일이 전부 있고 해시가 카탈로그와 같으며 카탈로그 버전이 앱과 맞는 상태다.
 */
data class ArtAuditReport(
    val checked: Int,
    val missing: List<String>,
    val mismatched: List<String>,
    val noHash: Int,
    val catalogVersion: Int?,
    val expectedVersion: Int,
    val error: String?,
    val elapsedMs: Long,
) {

    val versionMismatch: Boolean get() = catalogVersion != null && catalogVersion != expectedVersion

    val ok: Boolean
        get() = error == null && missing.isEmpty() && mismatched.isEmpty() && !versionMismatch

    /** 화면·로그에 한 줄로 남기는 요약. */
    fun summary(): String = when {
        error != null -> "아트 카탈로그를 읽지 못했습니다: $error · 그림은 실루엣으로 대체됩니다"
        checked == 0 -> "아트 카탈로그가 비어 있습니다 · 그림은 실루엣으로 대체됩니다"
        ok -> "아트 검증 OK · 파일 ${checked}개 · 해시 일치 · 카탈로그 v${catalogVersion ?: "-"}"
        else -> buildString {
            append("아트 검증 경고 · 파일 ${checked}개")
            if (missing.isNotEmpty()) append(" · 누락 ${missing.size}")
            if (mismatched.isNotEmpty()) append(" · 해시 불일치 ${mismatched.size}")
            if (versionMismatch) append(" · 카탈로그 v$catalogVersion ≠ 앱 v$expectedVersion")
            append(" · 해당 그림은 실루엣으로 대체")
        }
    }

    /** 진단 화면용 여러 줄. 누락 파일은 앞 5개만 보여 준다. */
    fun detail(): String = buildString {
        append("검증 ${checked}개 · ${elapsedMs}ms\n")
        append("카탈로그 v${catalogVersion ?: "없음"} (앱 기대 v$expectedVersion)\n")
        append("해시 없는 항목 $noHash\n")
        if (missing.isNotEmpty()) append("누락: ${missing.take(5).joinToString(", ")}${if (missing.size > 5) " 외 ${missing.size - 5}" else ""}\n")
        if (mismatched.isNotEmpty()) append("해시 불일치: ${mismatched.take(5).joinToString(", ")}${if (mismatched.size > 5) " 외 ${mismatched.size - 5}" else ""}\n")
        if (error != null) append("오류: $error\n")
        if (ok) append("상태: 정상")
    }.trim()
}

/**
 * 카탈로그에 적힌 파일이 실제로 있는지, 내용이 카탈로그의 `fileSha256` 과 같은지 본다.
 *
 * 손상·누락을 발견하면 [ArtAuditReport] 에 남기고, 그림은 [SpriteStore] 가 실루엣으로 대체한다
 * (회색 사각형으로 그리지 않는다 — 사람이 "로딩 중"으로 오해하지 않게).
 */
class ArtAudit(
    private val source: AssetSource,
    private val expectedVersion: Int,
) {

    fun run(catalog: ArtCatalog): ArtAuditReport {
        val started = System.currentTimeMillis()
        if (catalog.error != null) {
            return ArtAuditReport(
                0, emptyList(), emptyList(), 0, catalog.version, expectedVersion,
                catalog.error, System.currentTimeMillis() - started,
            )
        }
        val missing = ArrayList<String>()
        val mismatched = ArrayList<String>()
        var checked = 0
        var noHash = 0

        for (entry in catalog.entries + catalog.dirClasses.values.flatten()) {
            checked++
            val bytes = source.read(entry.file)
            if (bytes == null) {
                missing.add(entry.file)
                continue
            }
            val expected = entry.fileSha256
            if (expected == null) {
                noHash++
                continue
            }
            if (!sha256(bytes).equals(expected, ignoreCase = true)) {
                mismatched.add(entry.file)
            }
        }
        return ArtAuditReport(
            checked = checked,
            missing = missing,
            mismatched = mismatched,
            noHash = noHash,
            catalogVersion = catalog.version,
            expectedVersion = expectedVersion,
            error = null,
            elapsedMs = System.currentTimeMillis() - started,
        )
    }

    companion object {
        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
