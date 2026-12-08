package m.redmoonm.client

import m.redmoonm.client.render.TextClip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 텍스트 오버플로 규칙 검증: 패널 밖으로 글자가 넘치면 안 된다.
 * 실제 Paint 대신 1글자 = 10px 로 측정하는 가짜 측정기를 쓴다(규칙 자체를 검증).
 */
class TextClipTest {

    private val measure: (String) -> Float = { it.length * 10f }

    @Test
    fun shortTextIsUnchanged() {
        assertEquals("안녕하세요", TextClip.ellipsize("안녕하세요", 60f, measure))
    }

    @Test
    fun longTextEndsWithEllipsisAndFits() {
        val clipped = TextClip.ellipsize("아주 긴 퀘스트 제목입니다", 80f, measure)
        assertTrue("말줄임표로 끝난다: $clipped", clipped.endsWith("…"))
        assertTrue("폭 안에 들어온다: $clipped", measure(clipped) <= 80f)
    }

    @Test
    fun ellipsisAloneIsImpossibleForTinyWidth() {
        assertEquals("", TextClip.ellipsize("아무 글자", 5f, measure))
    }

    @Test
    fun zeroWidthDrawsNothing() {
        assertEquals("", TextClip.ellipsize("글자", 0f, measure))
    }

    @Test
    fun chatKeepsLastFourLines() {
        val lines = (1..10).map { "줄$it" }
        assertEquals(listOf("줄7", "줄8", "줄9", "줄10"), TextClip.tail(lines, 4))
    }

    @Test
    fun questKeepsFirstThreeLines() {
        val lines = (1..5).map { "임무$it" }
        assertEquals(listOf("임무1", "임무2", "임무3"), TextClip.head(lines, 3))
    }

    @Test
    fun fewerLinesThanLimitPassesThrough() {
        assertEquals(listOf("하나"), TextClip.tail(listOf("하나"), 4))
        assertEquals(emptyList<String>(), TextClip.head(emptyList(), 3))
    }
}
