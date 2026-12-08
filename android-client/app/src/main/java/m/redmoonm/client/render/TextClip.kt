package m.redmoonm.client.render

/**
 * 패널 밖으로 글자가 넘치지 않게 자르는 규칙(순수 Kotlin, 테스트 가능).
 *
 * 규칙
 *  - 폭 안에 들어오면 그대로 둔다.
 *  - 넘치면 글자 단위로 줄이며 끝에 `…` 를 붙인다(`…` 자체도 폭에 포함).
 *  - `…` 조차 안 들어가면 빈 문자열(그 자리에 아무것도 그리지 않는다).
 *  - 줄 수 제한: 채팅·퀘스트는 최근/앞쪽 N줄만 남긴다.
 */
object TextClip {

    fun ellipsize(source: String, maxWidth: Float, measure: (String) -> Float): String {
        if (source.isEmpty() || maxWidth <= 0f) return ""
        if (measure(source) <= maxWidth) return source
        val ellipsis = "…"
        if (measure(ellipsis) > maxWidth) return ""
        var end = source.length - 1
        while (end > 0) {
            val candidate = source.substring(0, end) + ellipsis
            if (measure(candidate) <= maxWidth) return candidate
            end--
        }
        return ellipsis
    }

    /** 최근 줄 우선(채팅 로그): 마지막 [maxLines] 줄. */
    fun tail(lines: List<String>, maxLines: Int): List<String> =
        if (maxLines <= 0) emptyList() else if (lines.size <= maxLines) lines else lines.subList(lines.size - maxLines, lines.size)

    /** 앞 줄 우선(퀘스트): 처음 [maxLines] 줄. */
    fun head(lines: List<String>, maxLines: Int): List<String> =
        if (maxLines <= 0) emptyList() else if (lines.size <= maxLines) lines else lines.subList(0, maxLines)
}
