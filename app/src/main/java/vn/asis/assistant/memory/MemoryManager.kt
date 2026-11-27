package vn.asis.assistant.memory

import org.json.JSONObject
import vn.asis.core.brain.GeminiBrain
import vn.asis.core.common.AsisLog
import vn.asis.core.common.ChatTurn
import vn.asis.core.data.ChatDao
import vn.asis.core.data.ConversationSummaryEntity
import vn.asis.core.data.MemoryDao
import vn.asis.core.data.MemoryNoteEntity

class MemoryManager(
    private val geminiBrain: GeminiBrain,
    private val memoryDao: MemoryDao,
    private val chatDao: ChatDao
) {

    suspend fun summarize(memberId: Long) {
        if (memberId <= 0L) return

        try {
            val existingSummary = memoryDao.summary(memberId)
            val newMessages = chatDao.since(memberId, existingSummary?.updatedAt ?: 0L)
            if (newMessages.size < 2) return

            val transcript = newMessages.takeLast(30).joinToString("\n") { msg ->
                val speaker = if (msg.role == ChatTurn.Role.USER.name) "Người dùng" else "Trợ lý"
                "$speaker: ${msg.text}"
            }

            val systemText = """
                Bạn là mô-đun rút trích trí nhớ cho trợ lý gia đình.
                Chỉ trả về ĐÚNG 1 đối tượng JSON hợp lệ (không thêm chữ, không markdown) theo mẫu:
                {"summary":"...","facts":["..."]}
                Quy tắc:
                - "summary": tóm tắt ngắn gọn bằng tiếng Việt (tối đa 300 ký tự) nội dung chính cuộc trò chuyện.
                - "facts": danh sách tối đa 5 thông tin ngắn gọn bằng tiếng Việt về sở thích, thói quen, môn học hoặc ngữ cảnh mới của người dùng (mảng rỗng [] nếu không có gì mới).
            """.trimIndent()

            val userText = buildString {
                if (!existingSummary?.summary.isNullOrBlank()) {
                    append("Tóm tắt trước đó: ").append(existingSummary?.summary).append("\n\n")
                }
                append("Các lượt trò chuyện mới:\n").append(transcript)
            }

            val raw = geminiBrain.generateText(systemText, userText) ?: return
            val cleaned = stripJsonFence(raw)
            val start = cleaned.indexOf('{')
            val end = cleaned.lastIndexOf('}')
            if (start < 0 || end <= start) {
                AsisLog.w("Memory JSON missing braces for member=$memberId")
                return
            }

            val jsonObj = JSONObject(cleaned.substring(start, end + 1))
            val now = System.currentTimeMillis()
            val summaryText = jsonObj.optString("summary", "").trim().take(300)
            if (summaryText.isNotEmpty()) {
                memoryDao.upsertSummary(
                    ConversationSummaryEntity(
                        memberId = memberId,
                        summary = summaryText,
                        updatedAt = now
                    )
                )
            }

            val existingNormalized = memoryDao.notes(memberId, 100)
                .map { it.content.trim().lowercase() }
                .toMutableSet()

            var addedCount = 0
            val factsArr = jsonObj.optJSONArray("facts")
            if (factsArr != null) {
                val limit = factsArr.length().coerceAtMost(5)
                for (i in 0 until limit) {
                    val fact = factsArr.optString(i, "").trim().take(120)
                    if (fact.isEmpty()) continue
                    val norm = fact.lowercase()
                    if (norm in existingNormalized) continue
                    existingNormalized.add(norm)
                    memoryDao.insertNote(
                        MemoryNoteEntity(
                            memberId = memberId,
                            category = "fact",
                            content = fact,
                            updatedAt = now
                        )
                    )
                    addedCount++
                }
            }

            memoryDao.deleteOldNotes(memberId, keep = 30)
            AsisLog.i("Memory updated member=$memberId facts+$addedCount")
        } catch (t: Throwable) {
            AsisLog.w("Memory update failed member=$memberId", t)
        }
    }

    private fun stripJsonFence(raw: String): String {
        return raw.trim()
            .removePrefix("```json")
            .removePrefix("```JSON")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
    }
}
