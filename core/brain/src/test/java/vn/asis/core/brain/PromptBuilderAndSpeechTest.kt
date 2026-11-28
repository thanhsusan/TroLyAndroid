package vn.asis.core.brain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.asis.core.common.AppMode
import vn.asis.core.common.ChatTurn
import vn.asis.core.common.MemberProfile

class PromptBuilderAndSpeechTest {

    private val builder = PromptBuilder()

    @Test
    fun systemInstructionIncludesChildSafetyAndExtraRules() {
        val ctx = ConversationContext(
            profile = MemberProfile(
                id = 2L,
                name = "Mít",
                honorific = "con",
                assistantSelfPronoun = "cô",
                mode = AppMode.CHILD
            ),
            history = emptyList(),
            memoryNotes = listOf("Thích học Toán"),
            summary = "Đã hỏi về bảng cửu chương",
            extraPromptRules = "Nhắc con uống nước đầy đủ."
        )

        val prompt = builder.systemInstruction(ctx)
        assertTrue(prompt.contains("trẻ em"))
        assertTrue(prompt.contains("Mít"))
        assertTrue(prompt.contains("con"))
        assertTrue(prompt.contains("Thích học Toán"))
        assertTrue(prompt.contains("Nhắc con uống nước đầy đủ."))
    }

    @Test
    fun contentsTruncatesHistoryToLast20Turns() {
        val history = (1..25).map { idx ->
            ChatTurn(
                role = if (idx % 2 == 0) ChatTurn.Role.MODEL else ChatTurn.Role.USER,
                text = "Turn $idx"
            )
        }
        val contents = builder.contents(history, "  Câu hỏi mới  ")
        assertTrue(contents.size == 21)
        assertTrue(contents.first().text == "Turn 6")
        assertTrue(contents.last().text == "Câu hỏi mới")
    }

    @Test
    fun speechTextSanitizeRemovesMarkdownBulletsAndEmojis() {
        val raw = "Chào **Mít**!\n- Mục 1: *Toán* `2+2=4` 🚀✨\n# Ghi chú"
        val clean = SpeechText.sanitize(raw)
        assertFalse(clean.contains("*"))
        assertFalse(clean.contains("#"))
        assertFalse(clean.contains("`"))
        assertFalse(clean.contains("🚀"))
        assertTrue(clean.contains("Chào Mít!"))
        assertTrue(clean.contains("Toán 2+2=4"))
    }
}
