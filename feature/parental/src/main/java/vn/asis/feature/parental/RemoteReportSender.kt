package vn.asis.feature.parental

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import vn.asis.core.common.AppMode
import vn.asis.core.common.AsisLog
import vn.asis.core.data.SecretStore
import vn.asis.core.data.SettingsRepository
import java.time.LocalTime
import java.time.format.DateTimeFormatter

data class TelegramPollResult(
    val executed: Int = 0,
    val autoBoundChatId: String? = null,
    val error: String? = null
)

class RemoteReportSender(
    private val client: OkHttpClient,
    private val settings: SettingsRepository,
    private val secretStore: SecretStore
) {

    suspend fun sendReport(
        eventTitle: String,
        memberName: String,
        mode: AppMode,
        currentApp: String?,
        usedSecondsToday: Int,
        dailyLimitMin: Int,
        force: Boolean = false
    ): Result<String> {
        if (!force && !settings.remoteReportEnabled.first()) {
            return Result.success("Báo cáo từ xa đang tắt")
        }

        val rawTopic = settings.ntfyTopic.first().trim()
        val ntfyTopic = rawTopic
            .removePrefix("https://ntfy.sh/")
            .removePrefix("http://ntfy.sh/")
            .trim('/')
            .trim()
        val tgToken = secretStore.get(SecretStore.TELEGRAM_BOT_TOKEN)?.trim().orEmpty()
        val tgChatId = settings.telegramChatId.first().trim()

        val hasNtfy = ntfyTopic.isNotEmpty()
        val hasTelegram = tgToken.isNotEmpty() && tgChatId.isNotEmpty()
        if (!hasNtfy && !hasTelegram) {
            return Result.failure(IllegalStateException("Chưa nhập mã kênh ntfy.sh hoặc thông tin Telegram Bot"))
        }

        val timeStr = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
        val modeLabel = when (mode) {
            AppMode.CHILD -> "Trẻ em"
            AppMode.ADULT -> "Người lớn"
            AppMode.GUEST -> "Khách"
        }
        val appDisplay = currentApp?.takeIf { it.isNotBlank() } ?: "Màn hình chính / Chưa xác định"
        val message = buildString {
            append("[ASIS ").append(timeStr).append("] ").append(eventTitle).append('\n')
            append("• Người dùng: ").append(memberName).append(" (").append(modeLabel).append(")\n")
            append("• Ứng dụng đang mở: ").append(appDisplay).append('\n')
            append("• Đã dùng hôm nay: ")
                .append(usedSecondsToday / 60).append(" phút ")
                .append(usedSecondsToday % 60).append(" giây / ")
                .append(dailyLimitMin).append(" phút")
        }

        return withContext(Dispatchers.IO) {
            val successes = mutableListOf<String>()
            val failures = mutableListOf<String>()

            if (hasNtfy) {
                try {
                    val req = Request.Builder()
                        .url("https://ntfy.sh/$ntfyTopic")
                        .addHeader("Title", "ASIS Bao cao may tinh bang")
                        .post(message.toRequestBody("text/plain; charset=utf-8".toMediaType()))
                        .build()
                    client.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            successes.add("ntfy.sh")
                        } else {
                            failures.add("ntfy.sh HTTP ${resp.code}")
                        }
                    }
                } catch (t: Throwable) {
                    AsisLog.w("Remote report ntfy.sh failed", t)
                    failures.add("ntfy.sh: ${t.message ?: "lỗi mạng"}")
                }
            }

            if (hasTelegram) {
                try {
                    val body = FormBody.Builder()
                        .add("chat_id", tgChatId)
                        .add("text", message)
                        .build()
                    val req = Request.Builder()
                        .url("https://api.telegram.org/bot$tgToken/sendMessage")
                        .post(body)
                        .build()
                    client.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            successes.add("Telegram")
                        } else {
                            val errBody = resp.body?.string()?.take(200).orEmpty()
                            AsisLog.w("Remote report Telegram HTTP ${resp.code}: $errBody")
                            failures.add("Telegram HTTP ${resp.code}")
                        }
                    }
                } catch (t: Throwable) {
                    AsisLog.w("Remote report Telegram failed", t)
                    failures.add("Telegram: lỗi kết nối")
                }
            }

            if (successes.isNotEmpty()) {
                AsisLog.i("Remote report sent via ${successes.joinToString(", ")}")
                val note = if (failures.isNotEmpty()) " (lỗi phụ: ${failures.joinToString("; ")})" else ""
                Result.success("Đã gửi báo cáo qua ${successes.joinToString(" + ")}$note")
            } else {
                Result.failure(IllegalStateException(failures.joinToString("; ")))
            }
        }
    }

    suspend fun sendTelegramReply(text: String, overrideChatId: String? = null): Boolean {
        val tgToken = secretStore.get(SecretStore.TELEGRAM_BOT_TOKEN)?.trim().orEmpty()
        val tgChatId = (overrideChatId ?: settings.telegramChatId.first()).trim()
        if (tgToken.isEmpty() || tgChatId.isEmpty() || text.isBlank()) {
            AsisLog.w("Telegram sendMessage skipped: hasToken=${tgToken.isNotEmpty()} hasChatId=${tgChatId.isNotEmpty()}")
            return false
        }

        return withContext(Dispatchers.IO) {
            try {
                val body = FormBody.Builder()
                    .add("chat_id", tgChatId)
                    .add("text", text)
                    .build()
                val req = Request.Builder()
                    .url("https://api.telegram.org/bot$tgToken/sendMessage")
                    .post(body)
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        true
                    } else {
                        val errBody = resp.body?.string()?.take(250).orEmpty()
                        AsisLog.w("Telegram sendMessage HTTP ${resp.code} chatId=$tgChatId: $errBody")
                        false
                    }
                }
            } catch (t: Throwable) {
                AsisLog.w("Telegram reply send failed", t)
                false
            }
        }
    }

    private fun deleteWebhookSync(tgToken: String) {
        try {
            val req = Request.Builder()
                .url("https://api.telegram.org/bot$tgToken/deleteWebhook")
                .post(FormBody.Builder().build())
                .build()
            client.newCall(req).execute().use { resp ->
                AsisLog.i("Telegram deleteWebhook HTTP ${resp.code}")
            }
        } catch (t: Throwable) {
            AsisLog.w("Telegram deleteWebhook failed", t)
        }
    }

    suspend fun pollTelegramCommands(
        onCommand: suspend (cmd: String, arg: String) -> String
    ): TelegramPollResult {
        val tgToken = secretStore.get(SecretStore.TELEGRAM_BOT_TOKEN)?.trim().orEmpty()
        if (tgToken.isEmpty()) {
            return TelegramPollResult(error = "Chưa lưu Telegram Bot Token")
        }

        var tgChatId = settings.telegramChatId.first().trim()
        val savedOffset = settings.telegramLastUpdateId.first()
        val offsetParam = if (savedOffset > 0L) "&offset=${savedOffset + 1}" else ""
        val url = "https://api.telegram.org/bot$tgToken/getUpdates?timeout=0&limit=20$offsetParam"

        var httpError: String? = null
        val rawBody = withContext(Dispatchers.IO) {
            try {
                val req = Request.Builder().url(url).get().build()
                client.newCall(req).execute().use { resp ->
                    if (resp.code == 409) {
                        AsisLog.w("Telegram getUpdates HTTP 409 (webhook active?), clearing webhook")
                        deleteWebhookSync(tgToken)
                        return@withContext null
                    }
                    if (!resp.isSuccessful) {
                        val errBody = resp.body?.string()?.take(200).orEmpty()
                        AsisLog.w("Telegram getUpdates HTTP ${resp.code}: $errBody")
                        httpError = "HTTP ${resp.code}"
                        return@withContext null
                    }
                    resp.body?.string()
                }
            } catch (t: Throwable) {
                AsisLog.d("Telegram poll failed: ${t.message}")
                httpError = t.message
                null
            }
        } ?: return TelegramPollResult(error = httpError)

        try {
            val root = JSONObject(rawBody)
            if (!root.optBoolean("ok", false)) return TelegramPollResult(error = "ok=false")
            val results = root.optJSONArray("result") ?: return TelegramPollResult()
            if (results.length() == 0) return TelegramPollResult()

            var maxUpdateId = savedOffset
            var autoBoundChatId: String? = null
            val pendingCommands = mutableListOf<Pair<String, String>>()

            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val updateId = item.optLong("update_id", 0L)
                if (updateId > maxUpdateId) {
                    maxUpdateId = updateId
                }
                if (updateId <= savedOffset) continue

                val msg = item.optJSONObject("message")
                    ?: item.optJSONObject("edited_message")
                    ?: continue
                val chatObj = msg.optJSONObject("chat") ?: continue
                val chatId = chatObj.opt("id")?.toString()?.trim().orEmpty()
                val chatType = chatObj.optString("type", "").trim()
                if (chatId.isEmpty()) continue

                if (tgChatId.isEmpty() || (chatType == "private" && chatId != tgChatId)) {
                    AsisLog.i("Telegram auto-binding private chatId=$chatId (was '$tgChatId')")
                    tgChatId = chatId
                    autoBoundChatId = chatId
                    settings.setTelegramChatId(chatId)
                } else if (chatId != tgChatId) {
                    AsisLog.w("Telegram ignored msg from chatId=$chatId (expected=$tgChatId, type=$chatType)")
                    continue
                }

                val text = msg.optString("text", "").trim()
                if (text.isEmpty()) continue

                val parts = text.split(Regex("\\s+"), limit = 2)
                val cmd = parts[0].substringBefore('@').lowercase()
                val arg = if (parts.size > 1) parts[1].trim() else ""
                val normalizedCmd = when (cmd) {
                    "/status", "status" -> "status"
                    "/lock", "khoa", "khóa" -> "lock"
                    "/unlock", "mokhoa", "mởkhóa", "mở" -> "unlock"
                    "/add15", "them15", "thêm15" -> "add15"
                    "/say", "noi", "nói" -> "say"
                    "/version", "version", "ver" -> "version"
                    "/sync", "sync" -> "sync"
                    else -> "help"
                }
                pendingCommands.add(normalizedCmd to arg)
            }

            if (maxUpdateId > savedOffset) {
                settings.setTelegramLastUpdateId(maxUpdateId)
            }

            val toExecute = pendingCommands.takeLast(3)
            var executed = 0
            for ((cmd, arg) in toExecute) {
                val replyText = onCommand(cmd, arg)
                if (replyText.isNotBlank()) {
                    val sent = sendTelegramReply(replyText, overrideChatId = tgChatId)
                    AsisLog.i("Telegram executed cmd=$cmd chatId=$tgChatId replyOk=$sent")
                    if (sent) executed++
                }
            }
            return TelegramPollResult(executed = executed, autoBoundChatId = autoBoundChatId)
        } catch (t: Throwable) {
            AsisLog.w("Telegram update parse failed", t)
            return TelegramPollResult(error = t.message)
        }
    }
}
