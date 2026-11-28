package vn.asis.assistant.brain

import kotlinx.coroutines.flow.first
import vn.asis.assistant.AppContainer
import vn.asis.core.brain.AssistantToolCall
import vn.asis.core.brain.AssistantToolDeclaration
import vn.asis.core.brain.AssistantToolParam
import vn.asis.core.common.AsisLog
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

class AssistantToolExecutor(
    private val container: AppContainer,
    private val onScheduleReminder: (minutes: Int, note: String) -> Unit
) {

    fun declarations(): List<AssistantToolDeclaration> = listOf(
        AssistantToolDeclaration(
            name = "get_current_time_and_date",
            description = "Lấy giờ hiện tại, thứ trong tuần và ngày tháng năm theo giờ Việt Nam."
        ),
        AssistantToolDeclaration(
            name = "get_screen_time_today",
            description = "Xem tổng số phút bé đã dùng các ứng dụng kiểm soát hôm nay, giới hạn ngày và top ứng dụng dùng nhiều nhất hôm nay."
        ),
        AssistantToolDeclaration(
            name = "send_message_to_parent",
            description = "Gửi một tin nhắn văn bản ngay lập tức cho phụ huynh qua Telegram khi người dùng yêu cầu nhắn cho bố mẹ.",
            parameters = listOf(
                AssistantToolParam(
                    name = "message",
                    type = "STRING",
                    description = "Nội dung tin nhắn cần gửi cho phụ huynh."
                )
            )
        ),
        AssistantToolDeclaration(
            name = "set_voice_reminder",
            description = "Đặt hẹn giờ đếm ngược từ 1 đến 180 phút để trợ lý nhắc to bằng giọng nói.",
            parameters = listOf(
                AssistantToolParam(
                    name = "minutes",
                    type = "INTEGER",
                    description = "Số phút chờ trước khi nhắc (từ 1 đến 180)."
                ),
                AssistantToolParam(
                    name = "note",
                    type = "STRING",
                    description = "Nội dung cần nhắc nhở khi hết giờ."
                )
            )
        )
    )

    suspend fun execute(call: AssistantToolCall): String {
        AsisLog.i("Executing AI tool name=${call.name} args=${call.args}")
        return when (call.name) {
            "get_current_time_and_date" -> {
                val now = LocalDateTime.now()
                val weekday = when (now.dayOfWeek) {
                    DayOfWeek.MONDAY -> "Thứ Hai"
                    DayOfWeek.TUESDAY -> "Thứ Ba"
                    DayOfWeek.WEDNESDAY -> "Thứ Tư"
                    DayOfWeek.THURSDAY -> "Thứ Năm"
                    DayOfWeek.FRIDAY -> "Thứ Sáu"
                    DayOfWeek.SATURDAY -> "Thứ Bảy"
                    DayOfWeek.SUNDAY -> "Chủ Nhật"
                    null -> ""
                }
                val timeStr = now.format(DateTimeFormatter.ofPattern("HH:mm"))
                val dateStr = now.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))
                "Hiện tại là $timeStr, $weekday ngày $dateStr."
            }

            "get_screen_time_today" -> {
                val usedSec = container.settings.getUsedSecondsToday()
                val limitMin = container.effectiveDailyLimitMinutes()
                val today = LocalDate.now().toEpochDay()
                val topApps = container.usageSessionDao.topAppsSince(today, 3)
                val topStr = if (topApps.isEmpty()) {
                    "Chưa ghi nhận ứng dụng nào đáng kể hôm nay."
                } else {
                    "Top ứng dụng hôm nay: " + topApps.joinToString(", ") {
                        "${it.appLabel} (${it.totalSeconds / 60} phút)"
                    }
                }
                "Hôm nay đã dùng ${usedSec / 60} phút ${usedSec % 60} giây trên giới hạn $limitMin phút. $topStr"
            }

            "send_message_to_parent" -> {
                val msg = call.args["message"].orEmpty().trim()
                if (msg.isEmpty()) {
                    return "Không có nội dung tin nhắn để gửi."
                }
                val tgToken = container.secretStore.get(vn.asis.core.data.SecretStore.TELEGRAM_BOT_TOKEN)?.trim().orEmpty()
                val tgChatId = container.settings.telegramChatId.first().trim()
                if (tgToken.isEmpty() || tgChatId.isEmpty()) {
                    return "Chưa cấu hình Telegram Bot nên chưa gửi được tin nhắn cho phụ huynh."
                }
                val profile = container.profileResolver.currentProfile()
                val ok = container.remoteReportSender.sendTelegramReply(
                    "💬 Tin nhắn từ ${profile.name} trên máy TCL:\n\"$msg\""
                )
                if (ok) "Đã gửi tin nhắn qua Telegram cho phụ huynh thành công." else "Gửi Telegram thất bại do lỗi mạng."
            }

            "set_voice_reminder" -> {
                val rawMin = call.args["minutes"]?.toDoubleOrNull()?.toInt() ?: 0
                val minutes = rawMin.coerceIn(1, 180)
                val note = call.args["note"].orEmpty().trim().ifEmpty { "Đến giờ như đã hẹn rồi!" }
                if (rawMin <= 0) {
                    return "Số phút hẹn phải từ 1 trở lên."
                }
                onScheduleReminder(minutes, note)
                "Đã đặt nhắc nhở sau $minutes phút với nội dung: $note"
            }

            else -> "Công cụ '${call.name}' chưa được hỗ trợ."
        }
    }
}
