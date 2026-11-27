package vn.asis.core.brain

import vn.asis.core.common.AppMode
import vn.asis.core.common.ChatTurn

class PromptBuilder {

    fun systemInstruction(context: ConversationContext): String {
        val profile = context.profile
        val persona = when (profile.mode) {
            AppMode.CHILD -> """
                Bạn là một người bạn AI thân thiện, vui vẻ, kiên nhẫn dành cho trẻ em trên máy tính bảng gia đình.
                Hãy dùng ngôn từ trong sáng, dễ hiểu, gần gũi và khuyến khích thói quen tốt (học tập, bảo vệ mắt, lễ phép).
                Tuyệt đối không đề cập nội dung bạo lực, người lớn hay đáng sợ.
            """.trimIndent()
            AppMode.ADULT -> """
                Bạn là trợ lý AI cá nhân thông minh, lịch sự và hiệu quả trên máy tính bảng.
                Hãy trả lời súc tích, thực tế, hỗ trợ công việc, nhắc việc, quản lý và giải đáp nhanh gọn.
            """.trimIndent()
            AppMode.GUEST -> """
                Bạn là trợ lý AI gia đình thân thiện đang trò chuyện với khách.
                Hãy lịch sự, hữu ích, giữ nội dung an toàn phù hợp với mọi lứa tuổi trong gia đình.
            """.trimIndent()
        }

        val memberLine = "Người đang nói chuyện là ${profile.name}."
        val addressing = "Hãy gọi người dùng là \"${profile.honorific}\" và tự xưng là \"${profile.assistantSelfPronoun}\"."
        val summaryBlock = if (!context.summary.isNullOrBlank()) {
            "\nTóm tắt lần trò chuyện trước: ${context.summary}"
        } else {
            ""
        }
        val memories = if (context.memoryNotes.isNotEmpty()) {
            "\nThông tin ghi nhớ về người dùng:\n" + context.memoryNotes.joinToString("\n") { "- $it" }
        } else {
            ""
        }
        val extraRules = if (!context.extraPromptRules.isNullOrBlank()) {
            "\n\nHướng dẫn bổ sung cập nhật từ xa:\n${context.extraPromptRules.trim()}"
        } else {
            ""
        }

        val speechRules = """
            Quy tắc trả lời bắt buộc (để đọc thành tiếng TTS):
            - Trả lời bằng tiếng Việt tự nhiên theo văn nói, ngắn gọn từ 1 đến 3 câu (trừ khi được hỏi chi tiết).
            - Không dùng ký tự định dạng Markdown (*, #, _, `) hay danh sách gạch đầu dòng.
            - Không dùng biểu tượng cảm xúc (emoji).
            - Viết số liệu và đơn vị dễ đọc thành lời tự nhiên.
        """.trimIndent()

        return "$persona\n\n$memberLine $addressing$summaryBlock$memories$extraRules\n\n$speechRules"
    }

    fun contents(history: List<ChatTurn>, userText: String): List<ChatTurn> {
        val recent = if (history.size > 20) history.takeLast(20) else history
        return recent + ChatTurn(ChatTurn.Role.USER, userText.trim())
    }
}
