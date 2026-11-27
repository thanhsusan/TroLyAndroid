package vn.asis.core.brain

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import vn.asis.core.common.AppMode
import vn.asis.core.common.AsisLog
import vn.asis.core.common.ChatTurn
import java.io.IOException

@OptIn(ExperimentalSerializationApi::class)
class GeminiBrain(
    private val client: OkHttpClient,
    private val apiKeyProvider: suspend () -> String?,
    private val modelProvider: suspend () -> String,
    private val promptBuilder: PromptBuilder = PromptBuilder(),
    private val fallbackModelsProvider: suspend () -> List<String> = { emptyList() }
) : LlmProvider {

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
    }

    @Volatile
    private var cachedModels: List<String> = emptyList()

    suspend fun listAvailableModels(): List<String> = withContext(Dispatchers.IO) {
        val apiKey = apiKeyProvider()?.trim().orEmpty()
        if (apiKey.isEmpty()) return@withContext emptyList()

        val request = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models?pageSize=100")
            .addHeader("x-goog-api-key", apiKey)
            .get()
            .build()

        try {
            client.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    AsisLog.w("Gemini listModels HTTP ${response.code}: ${rawBody.take(200)}")
                    return@withContext emptyList()
                }
                val parsed = json.decodeFromString<ListModelsResponse>(rawBody)
                val models = parsed.models.orEmpty()
                    .filter { it.supportedGenerationMethods?.contains("generateContent") == true }
                    .map { it.name.removePrefix("models/") }
                    .filter { it.startsWith("gemini-") && it != DEPRECATED_MODEL }
                    .sortedWith(
                        compareBy<String>(
                            { !it.contains("flash", ignoreCase = true) },
                            { !it.contains("lite", ignoreCase = true) },
                            { it }
                        )
                    )
                cachedModels = models
                AsisLog.i("Gemini listModels loaded ${models.size} models")
                models
            }
        } catch (t: Throwable) {
            AsisLog.w("Gemini listModels failed", t)
            emptyList()
        }
    }

    override suspend fun reply(context: ConversationContext, userText: String): LlmReply {
        val systemText = promptBuilder.systemInstruction(context)
        val turns = promptBuilder.contents(context.history, userText)
        val childSafety = if (context.profile.mode != AppMode.ADULT) CHILD_SAFETY_SETTINGS else null
        return executeWithRetryAndFallback(systemText, turns, childSafety)
    }

    suspend fun generateText(systemText: String, userText: String): String? {
        val turns = listOf(ChatTurn(ChatTurn.Role.USER, userText))
        return when (val result = executeWithRetryAndFallback(systemText, turns, null)) {
            is LlmReply.Text -> result.text
            is LlmReply.Error -> null
        }
    }

    private suspend fun executeWithRetryAndFallback(
        systemText: String,
        turns: List<ChatTurn>,
        safetySettings: List<SafetySetting>?
    ): LlmReply {
        val apiKey = apiKeyProvider()?.trim().orEmpty()
        if (apiKey.isEmpty()) {
            return LlmReply.Error(LlmErrorKind.NO_KEY, "Chưa cấu hình Gemini API Key")
        }

        val primaryModel = modelProvider().trim().ifEmpty { DEFAULT_MODEL }

        var primaryOutcome = callModel(apiKey, primaryModel, systemText, turns, safetySettings)
        if (primaryOutcome.shouldRetrySameModel()) {
            AsisLog.i("Retrying Gemini model '$primaryModel' after transient failure")
            delay(800L)
            primaryOutcome = callModel(apiKey, primaryModel, systemText, turns, safetySettings)
        }

        if (primaryOutcome.reply is LlmReply.Text) {
            return primaryOutcome.reply
        }

        if (primaryOutcome.shouldTryFallback()) {
            val remoteFallbacks = fallbackModelsProvider()
            val dynamicModels = cachedModels.ifEmpty { listAvailableModels() }
            val candidates = (remoteFallbacks + dynamicModels + STATIC_FALLBACK_MODELS)
                .distinct()
                .filter { it != primaryModel && it != DEPRECATED_MODEL }
                .take(3)

            var lastOutcome = primaryOutcome
            for (candidate in candidates) {
                AsisLog.i("Primary model '$primaryModel' unavailable (${primaryOutcome.httpCode}), trying fallback '$candidate'")
                val outcome = callModel(apiKey, candidate, systemText, turns, safetySettings)
                if (outcome.reply is LlmReply.Text) {
                    AsisLog.i("Gemini fallback succeeded with model=$candidate")
                    return outcome.reply
                }
                lastOutcome = outcome
                val err = outcome.reply as? LlmReply.Error
                if (err?.kind == LlmErrorKind.AUTH || err?.kind == LlmErrorKind.BLOCKED) {
                    return err
                }
            }
            return lastOutcome.reply
        }

        return primaryOutcome.reply
    }

    private suspend fun callModel(
        apiKey: String,
        model: String,
        systemText: String,
        turns: List<ChatTurn>,
        safetySettings: List<SafetySetting>?
    ): CallOutcome {
        val firstAttempt = executeRequest(
            apiKey = apiKey,
            model = model,
            systemText = systemText,
            turns = turns,
            safetySettings = safetySettings,
            includeThinkingConfig = true
        )

        if (firstAttempt is AttemptResult.RetryWithoutThinking) {
            AsisLog.w("Model '$model' rejected thinkingConfig; retrying without it")
            return executeRequest(
                apiKey = apiKey,
                model = model,
                systemText = systemText,
                turns = turns,
                safetySettings = safetySettings,
                includeThinkingConfig = false
            ).toOutcome()
        }
        return firstAttempt.toOutcome()
    }

    private suspend fun executeRequest(
        apiKey: String,
        model: String,
        systemText: String,
        turns: List<ChatTurn>,
        safetySettings: List<SafetySetting>?,
        includeThinkingConfig: Boolean
    ): AttemptResult = withContext(Dispatchers.IO) {
        val payload = GenerateContentRequest(
            systemInstruction = ContentPayload(
                role = null,
                parts = listOf(PartPayload(text = systemText))
            ),
            contents = turns.map { turn ->
                ContentPayload(
                    role = if (turn.role == ChatTurn.Role.USER) "user" else "model",
                    parts = listOf(PartPayload(text = turn.text))
                )
            },
            generationConfig = GenerationConfig(
                temperature = 0.8,
                maxOutputTokens = 512,
                thinkingConfig = if (includeThinkingConfig) ThinkingConfig(thinkingBudget = 0) else null
            ),
            safetySettings = safetySettings
        )

        val requestBody = json.encodeToString(payload)
            .toRequestBody("application/json; charset=utf-8".toMediaType())

        val request = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
            .addHeader("x-goog-api-key", apiKey)
            .post(requestBody)
            .build()

        try {
            client.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val snippet = rawBody.take(300)
                    AsisLog.w("Gemini HTTP ${response.code} ($model): $snippet")
                    if (response.code == 400 && includeThinkingConfig && snippet.contains("thinking", ignoreCase = true)) {
                        return@withContext AttemptResult.RetryWithoutThinking
                    }
                    val kind = when {
                        response.code == 401 || response.code == 403 -> LlmErrorKind.AUTH
                        response.code == 400 && snippet.contains("API key", ignoreCase = true) -> LlmErrorKind.AUTH
                        response.code == 429 -> LlmErrorKind.RATE_LIMIT
                        response.code in 500..599 -> LlmErrorKind.SERVER
                        else -> LlmErrorKind.UNKNOWN
                    }
                    val parsedErr = runCatching { json.decodeFromString<GenerateContentResponse>(rawBody).error?.message }.getOrNull()
                    return@withContext AttemptResult.Done(
                        CallOutcome(
                            reply = LlmReply.Error(kind, parsedErr ?: "HTTP ${response.code}: ${snippet.take(120)}"),
                            httpCode = response.code
                        )
                    )
                }

                val parsed = json.decodeFromString<GenerateContentResponse>(rawBody)
                val firstCandidate = parsed.candidates?.firstOrNull()
                if (firstCandidate == null) {
                    val blockReason = parsed.promptFeedback?.blockReason
                    val err = if (!blockReason.isNullOrBlank()) {
                        LlmReply.Error(LlmErrorKind.BLOCKED, "Nội dung bị chặn ($blockReason)")
                    } else {
                        LlmReply.Error(LlmErrorKind.UNKNOWN, "Không nhận được phản hồi từ Gemini")
                    }
                    return@withContext AttemptResult.Done(CallOutcome(err, response.code))
                }

                if (firstCandidate.finishReason == "SAFETY") {
                    return@withContext AttemptResult.Done(
                        CallOutcome(LlmReply.Error(LlmErrorKind.BLOCKED, "Phản hồi bị lọc an toàn"), response.code)
                    )
                }

                val text = firstCandidate.content?.parts
                    ?.mapNotNull { it.text }
                    ?.joinToString(" ")
                    ?.trim()
                    .orEmpty()

                return@withContext if (text.isNotEmpty()) {
                    AttemptResult.Done(CallOutcome(LlmReply.Text(text), response.code))
                } else {
                    AttemptResult.Done(
                        CallOutcome(LlmReply.Error(LlmErrorKind.UNKNOWN, "Gemini trả về nội dung rỗng"), response.code)
                    )
                }
            }
        } catch (io: IOException) {
            AsisLog.w("Gemini network IOException ($model)", io)
            AttemptResult.Done(CallOutcome(LlmReply.Error(LlmErrorKind.NETWORK, io.message ?: "Lỗi kết nối mạng")))
        } catch (t: Throwable) {
            AsisLog.e("Gemini unexpected error ($model)", t)
            AttemptResult.Done(CallOutcome(LlmReply.Error(LlmErrorKind.UNKNOWN, t.message ?: "Lỗi không xác định")))
        }
    }

    private data class CallOutcome(
        val reply: LlmReply,
        val httpCode: Int? = null
    ) {
        fun shouldRetrySameModel(): Boolean {
            return httpCode == 503 || (reply as? LlmReply.Error)?.kind == LlmErrorKind.NETWORK
        }

        fun shouldTryFallback(): Boolean {
            return httpCode == 503 || httpCode == 404
        }
    }

    private sealed interface AttemptResult {
        data object RetryWithoutThinking : AttemptResult
        data class Done(val outcome: CallOutcome) : AttemptResult

        fun toOutcome(): CallOutcome = when (this) {
            is Done -> outcome
            RetryWithoutThinking -> CallOutcome(LlmReply.Error(LlmErrorKind.UNKNOWN, "Lỗi cấu hình model"))
        }
    }

    @Serializable
    private data class ListModelsResponse(
        val models: List<ModelInfo>? = null
    )

    @Serializable
    private data class ModelInfo(
        val name: String,
        val supportedGenerationMethods: List<String>? = null
    )

    @Serializable
    private data class GenerateContentRequest(
        val systemInstruction: ContentPayload? = null,
        val contents: List<ContentPayload>,
        val generationConfig: GenerationConfig? = null,
        val safetySettings: List<SafetySetting>? = null
    )

    @Serializable
    private data class ContentPayload(
        val role: String? = null,
        val parts: List<PartPayload>
    )

    @Serializable
    private data class PartPayload(
        val text: String? = null
    )

    @Serializable
    private data class GenerationConfig(
        val temperature: Double,
        val maxOutputTokens: Int,
        val thinkingConfig: ThinkingConfig? = null
    )

    @Serializable
    private data class ThinkingConfig(
        val thinkingBudget: Int
    )

    @Serializable
    private data class SafetySetting(
        val category: String,
        val threshold: String
    )

    @Serializable
    private data class GenerateContentResponse(
        val candidates: List<Candidate>? = null,
        val promptFeedback: PromptFeedback? = null,
        val error: ApiError? = null
    )

    @Serializable
    private data class Candidate(
        val content: ContentPayload? = null,
        val finishReason: String? = null
    )

    @Serializable
    private data class PromptFeedback(
        val blockReason: String? = null
    )

    @Serializable
    private data class ApiError(
        val code: Int? = null,
        val message: String? = null
    )

    companion object {
        const val DEFAULT_MODEL = "gemini-3.1-flash-lite"
        private const val DEPRECATED_MODEL = "gemini-2.5-flash"
        private val STATIC_FALLBACK_MODELS = listOf(
            "gemini-3.8-flash-lite",
            "gemini-2.5-flash-lite",
            "gemini-2.0-flash",
            "gemini-2.0-flash-lite",
            "gemini-flash-latest",
            "gemini-flash-lite-latest",
            "gemini-3.8-flash"
        )

        private val CHILD_SAFETY_SETTINGS = listOf(
            SafetySetting("HARM_CATEGORY_HARASSMENT", "BLOCK_LOW_AND_ABOVE"),
            SafetySetting("HARM_CATEGORY_HATE_SPEECH", "BLOCK_LOW_AND_ABOVE"),
            SafetySetting("HARM_CATEGORY_SEXUALLY_EXPLICIT", "BLOCK_LOW_AND_ABOVE"),
            SafetySetting("HARM_CATEGORY_DANGEROUS_CONTENT", "BLOCK_LOW_AND_ABOVE")
        )
    }
}
