package vn.asis.core.brain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiBrainLogicTest {

    @Test
    fun `extractReadySentences handles Vietnamese punctuation and abbreviations`() {
        val buf = StringBuilder("Hôm nay trời rất đẹp ở TP. HCM. Chúng ta đi dạo nhé! Bạn có thích không?")
        val sentences = SpeechText.extractReadySentences(buf)

        assertEquals(
            listOf(
                "Hôm nay trời rất đẹp ở TP. HCM.",
                "Chúng ta đi dạo nhé!"
            ),
            sentences
        )
        assertEquals(" Bạn có thích không?", buf.toString())
    }

    @Test
    fun `extractReadySentences preserves decimals and thousands separators`() {
        val buf = StringBuilder("Giá vàng hôm nay là 10.000 đồng và điểm trung bình đạt 3.5 nhé. Ngày mai tiếp tục.")
        val sentences = SpeechText.extractReadySentences(buf)

        assertEquals(
            listOf("Giá vàng hôm nay là 10.000 đồng và điểm trung bình đạt 3.5 nhé."),
            sentences
        )
        assertEquals(" Ngày mai tiếp tục.", buf.toString())
    }

    @Test
    fun `extractReadySentences splits long comma clause after threshold and keeps short clause buffered`() {
        val shortBuf = StringBuilder("Xin chào bạn,")
        assertEquals(emptyList<String>(), SpeechText.extractReadySentences(shortBuf))

        val longBuf = StringBuilder("Hôm nay thời tiết Hà Nội sáng sớm có sương mù nhẹ và gió mát dễ chịu, rất thích hợp để đi bộ.")
        val sentences = SpeechText.extractReadySentences(longBuf)
        assertEquals(
            listOf("Hôm nay thời tiết Hà Nội sáng sớm có sương mù nhẹ và gió mát dễ chịu,"),
            sentences
        )
        assertEquals(" rất thích hợp để đi bộ.", longBuf.toString())
    }

    @Test
    fun `thinkingLevelForModel maps Gemini 3x and 4x models without thinkingBudget`() {
        assertEquals("MINIMAL", GeminiBrain.thinkingLevelForModel("gemini-3.5-flash-lite"))
        assertEquals("MINIMAL", GeminiBrain.thinkingLevelForModel("gemini-3.1-flash-lite-preview"))
        assertEquals("MINIMAL", GeminiBrain.thinkingLevelForModel("gemini-3.6-flash"))
        assertEquals("MINIMAL", GeminiBrain.thinkingLevelForModel("gemini-3-flash"))
        assertEquals("LOW", GeminiBrain.thinkingLevelForModel("gemini-4-hydrogen"))
        assertEquals("LOW", GeminiBrain.thinkingLevelForModel("gemini-3.8-flash"))
        assertEquals("LOW", GeminiBrain.thinkingLevelForModel("gemini-3.1-pro"))
        assertNull(GeminiBrain.thinkingLevelForModel("custom-model"))
    }

    @Test
    fun `isDeprecatedOrInvalidModel filters obsolete Gemini variants`() {
        assertTrue(GeminiBrain.isDeprecatedOrInvalidModel("gemini-3.8-flash-lite"))
        assertTrue(GeminiBrain.isDeprecatedOrInvalidModel("gemini-2.5-flash"))
        assertTrue(GeminiBrain.isDeprecatedOrInvalidModel("gemini-2.0-flash"))
        assertTrue(GeminiBrain.isDeprecatedOrInvalidModel("gemini-1.5-pro"))
        assertFalse(GeminiBrain.isDeprecatedOrInvalidModel("gemini-3.5-flash-lite"))
        assertFalse(GeminiBrain.isDeprecatedOrInvalidModel("gemini-4-hydrogen"))
    }

    @Test
    fun `resolveFallbackCandidates deduplicates excludes primary and caps at two valid models`() {
        val result = GeminiBrain.resolveFallbackCandidates(
            primaryModel = "gemini-3.5-flash-lite",
            remoteFallbacks = listOf(
                "gemini-2.5-flash",
                "gemini-3.8-flash-lite",
                "gemini-3.5-flash-lite",
                "gemini-4-hydrogen"
            ),
            cachedModels = listOf(
                "gemini-4-hydrogen",
                "gemini-3.6-flash",
                "gemini-3.1-flash-lite"
            )
        )

        assertEquals(listOf("gemini-4-hydrogen", "gemini-3.6-flash"), result)
    }
}
