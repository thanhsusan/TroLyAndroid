package vn.asis.core.brain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import vn.asis.core.common.AppMode
import vn.asis.core.common.AsisLog
import vn.asis.core.common.ChatTurn
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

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

    private val streamClient: OkHttpClient by lazy {
        client.newBuilder()
            .callTimeout(35, TimeUnit.SECONDS)
            .readTimeout(18, TimeUnit.SECONDS)
            .build()
    }

    @Volatile
    private var cachedModels: List<String> = emptyList()

    private val modelsWithoutThinking = ConcurrentHashMap.newKeySet<String>()
    private val modelsWithoutTools = ConcurrentHashMap.newKeySet<String>()

    suspend fun listAvailableModels(): List<String> = withContext(Dispatchers.IO) {
        val apiKey = apiKeyProvider()?.trim().orEmpty()
        if (apiKey.isEmpty()) return@withContext emptyList()

        val request = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models?pageSize=100")
            .addHeader("x-goog-api-key", apiKey)
            .get()
            .build()

        try {
            awaitResponse(request).use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    AsisLog.w("Gemini listModels HTTP ${response.code}: ${rawBody.take(200)}")
                    return@withContext emptyList()
                }
                val parsed = json.decodeFromString<ListModelsResponse>(rawBody)
                val models = parsed.models.orEmpty()
                    .filter { it.supportedGenerationMethods?.contains("generateContent") == true }
                    .map { it.name.removePrefix("models/") }
                    .filter { it.startsWith("gemini-") && !isDeprecatedOrInvalidModel(it) }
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
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            AsisLog.w("Gemini listModels failed", t)
            emptyList()
        }
    }

    private suspend fun dynamicFallbackModels(deadlineMs: Long): List<String> {
        if (cachedModels.isNotEmpty()) return cachedModels
        return if ((deadlineMs - System.currentTimeMillis()) > MIN_FALLBACK_REMAINING_MS + 3_000L) {
            withTimeoutOrNull(2_500L) { listAvailableModels() }.orEmpty()
        } else {
            emptyList()
        }
    }

    override suspend fun reply(context: ConversationContext, userText: String): LlmReply {
        val systemText = promptBuilder.systemInstruction(context)
        val contents = toContentPayloads(promptBuilder.contents(context.history, userText))
        val childSafety = if (context.profile.mode != AppMode.ADULT) CHILD_SAFETY_SETTINGS else null
        return executeWithRetryAndFallback(systemText, contents, childSafety)
    }

    suspend fun replyWithTools(
        context: ConversationContext,
        userText: String,
        tools: List<AssistantToolDeclaration>,
        toolExecutor: ToolExecutor
    ): LlmReply {
        if (tools.isEmpty()) return reply(context, userText)
        val systemText = promptBuilder.systemInstruction(context)
        val contents = toContentPayloads(promptBuilder.contents(context.history, userText))
        val childSafety = if (context.profile.mode != AppMode.ADULT) CHILD_SAFETY_SETTINGS else null
        val toolPayloads = buildToolPayloads(tools)
        return executeWithRetryAndFallback(systemText, contents, childSafety, toolPayloads, toolExecutor)
    }

    suspend fun replyStreamWithTools(
        context: ConversationContext,
        userText: String,
        tools: List<AssistantToolDeclaration>,
        toolExecutor: ToolExecutor,
        onToolStatus: (suspend (toolName: String) -> Unit)? = null,
        onTextDelta: suspend (String) -> Unit
    ): LlmReply {
        val apiKey = apiKeyProvider()?.trim().orEmpty()
        if (apiKey.isEmpty()) {
            return LlmReply.Error(LlmErrorKind.NO_KEY, "Chưa cấu hình Gemini API Key")
        }

        val systemText = promptBuilder.systemInstruction(context)
        val contents = toContentPayloads(promptBuilder.contents(context.history, userText))
        val childSafety = if (context.profile.mode != AppMode.ADULT) CHILD_SAFETY_SETTINGS else null
        val toolPayloads = if (tools.isNotEmpty()) buildToolPayloads(tools) else null

        val primaryModel = modelProvider().trim().ifEmpty { DEFAULT_MODEL }
        val deadlineMs = System.currentTimeMillis() + TOTAL_DEADLINE_MS

        var primaryOutcome = streamModel(
            apiKey = apiKey,
            model = primaryModel,
            systemText = systemText,
            initialContents = contents,
            safetySettings = childSafety,
            tools = toolPayloads,
            toolExecutor = toolExecutor,
            onToolStatus = onToolStatus,
            onTextDelta = onTextDelta
        )

        if (!primaryOutcome.emittedAnyText && primaryOutcome.shouldRetrySameModel() &&
            (deadlineMs - System.currentTimeMillis()) > MIN_RETRY_REMAINING_MS
        ) {
            AsisLog.i("Retrying Gemini stream '$primaryModel' after transient failure")
            delay(300L)
            primaryOutcome = streamModel(
                apiKey = apiKey,
                model = primaryModel,
                systemText = systemText,
                initialContents = contents,
                safetySettings = childSafety,
                tools = toolPayloads,
                toolExecutor = toolExecutor,
                onToolStatus = onToolStatus,
                onTextDelta = onTextDelta
            )
        }

        if (primaryOutcome.reply is LlmReply.Text || primaryOutcome.emittedAnyText) {
            return primaryOutcome.reply
        }

        if (primaryOutcome.shouldTryFallback()) {
            val remoteFallbacks = fallbackModelsProvider()
            val dynamicModels = dynamicFallbackModels(deadlineMs)
            val candidates = resolveFallbackCandidates(primaryModel, remoteFallbacks, dynamicModels)
            var lastOutcome = primaryOutcome
            for (candidate in candidates) {
                if ((deadlineMs - System.currentTimeMillis()) <= MIN_FALLBACK_REMAINING_MS) break
                AsisLog.i("Primary stream '$primaryModel' failed (${primaryOutcome.httpCode ?: "net"}), trying fallback '$candidate'")
                val outcome = streamModel(
                    apiKey = apiKey,
                    model = candidate,
                    systemText = systemText,
                    initialContents = contents,
                    safetySettings = childSafety,
                    tools = toolPayloads,
                    toolExecutor = toolExecutor,
                    onToolStatus = onToolStatus,
                    onTextDelta = onTextDelta
                )
                if (outcome.reply is LlmReply.Text || outcome.emittedAnyText) {
                    AsisLog.i("Gemini stream fallback succeeded with model=$candidate")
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

    suspend fun replyWithImage(
        context: ConversationContext,
        userText: String,
        jpegBase64: String
    ): LlmReply {
        val systemText = promptBuilder.systemInstruction(context)
        val historyContents = toContentPayloads(
            if (context.history.size > 12) context.history.takeLast(12) else context.history
        )
        val imageTurn = ContentPayload(
            role = "user",
            parts = listOf(
                PartPayload(text = userText.trim()),
                PartPayload(inlineData = InlineDataPayload(mimeType = "image/jpeg", data = jpegBase64))
            )
        )
        val childSafety = if (context.profile.mode != AppMode.ADULT) CHILD_SAFETY_SETTINGS else null
        return executeWithRetryAndFallback(systemText, historyContents + imageTurn, childSafety)
    }

    suspend fun generateText(systemText: String, userText: String): String? {
        val contents = toContentPayloads(listOf(ChatTurn(ChatTurn.Role.USER, userText)))
        return when (val result = executeWithRetryAndFallback(systemText, contents, null)) {
            is LlmReply.Text -> result.text
            is LlmReply.Error -> null
        }
    }

    private fun toContentPayloads(turns: List<ChatTurn>): List<ContentPayload> {
        return turns.map { turn ->
            ContentPayload(
                role = if (turn.role == ChatTurn.Role.USER) "user" else "model",
                parts = listOf(PartPayload(text = turn.text))
            )
        }
    }

    private fun buildToolPayloads(declarations: List<AssistantToolDeclaration>): List<ToolPayload> {
        val fnDecls = declarations.map { decl ->
            val schema = if (decl.parameters.isEmpty()) {
                null
            } else {
                SchemaPayload(
                    type = "OBJECT",
                    properties = decl.parameters.associate { p ->
                        p.name to PropertySchemaPayload(type = p.type, description = p.description)
                    },
                    required = decl.parameters.filter { it.required }.map { it.name }
                )
            }
            FunctionDeclarationPayload(
                name = decl.name,
                description = decl.description,
                parameters = schema
            )
        }
        return listOf(ToolPayload(functionDeclarations = fnDecls))
    }

    private suspend fun executeWithRetryAndFallback(
        systemText: String,
        contents: List<ContentPayload>,
        safetySettings: List<SafetySetting>?,
        tools: List<ToolPayload>? = null,
        toolExecutor: ToolExecutor? = null
    ): LlmReply {
        val apiKey = apiKeyProvider()?.trim().orEmpty()
        if (apiKey.isEmpty()) {
            return LlmReply.Error(LlmErrorKind.NO_KEY, "Chưa cấu hình Gemini API Key")
        }

        val primaryModel = modelProvider().trim().ifEmpty { DEFAULT_MODEL }
        val deadlineMs = System.currentTimeMillis() + TOTAL_DEADLINE_MS

        var primaryOutcome = callModel(apiKey, primaryModel, systemText, contents, safetySettings, tools, toolExecutor)
        if (primaryOutcome.shouldRetrySameModel() &&
            (deadlineMs - System.currentTimeMillis()) > MIN_RETRY_REMAINING_MS
        ) {
            AsisLog.i("Retrying Gemini model '$primaryModel' after transient failure")
            delay(300L)
            primaryOutcome = callModel(apiKey, primaryModel, systemText, contents, safetySettings, tools, toolExecutor)
        }

        if (primaryOutcome.reply is LlmReply.Text) {
            return primaryOutcome.reply
        }

        if (primaryOutcome.shouldTryFallback()) {
            val remoteFallbacks = fallbackModelsProvider()
            val dynamicModels = dynamicFallbackModels(deadlineMs)
            val candidates = resolveFallbackCandidates(primaryModel, remoteFallbacks, dynamicModels)

            var lastOutcome = primaryOutcome
            for (candidate in candidates) {
                if ((deadlineMs - System.currentTimeMillis()) <= MIN_FALLBACK_REMAINING_MS) break
                AsisLog.i("Primary model '$primaryModel' unavailable (${primaryOutcome.httpCode ?: "net"}), trying fallback '$candidate'")
                val outcome = callModel(apiKey, candidate, systemText, contents, safetySettings, tools, toolExecutor)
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

    private suspend fun streamModel(
        apiKey: String,
        model: String,
        systemText: String,
        initialContents: List<ContentPayload>,
        safetySettings: List<SafetySetting>?,
        tools: List<ToolPayload>?,
        toolExecutor: ToolExecutor?,
        onToolStatus: (suspend (String) -> Unit)?,
        onTextDelta: suspend (String) -> Unit
    ): CallOutcome {
        var workingContents = initialContents
        var useThinking = model !in modelsWithoutThinking && thinkingLevelForModel(model) != null
        var useTools = tools != null && toolExecutor != null && model !in modelsWithoutTools
        val emittedText = StringBuilder()

        for (round in 0 until 3) {
            val activeTools = if (useTools) tools else null
            val outcome = executeStreamRound(
                apiKey = apiKey,
                model = model,
                systemText = systemText,
                contents = workingContents,
                safetySettings = safetySettings,
                thinkingLevel = if (useThinking) thinkingLevelForModel(model) else null,
                tools = activeTools,
                emittedText = emittedText,
                onTextDelta = onTextDelta
            )
            when (outcome) {
                is AttemptResult.RetryWithoutThinking -> {
                    AsisLog.w("Stream model '$model' rejected thinkingConfig; caching and retrying without it")
                    modelsWithoutThinking.add(model)
                    useThinking = false
                    val retry = executeStreamRound(
                        apiKey = apiKey,
                        model = model,
                        systemText = systemText,
                        contents = workingContents,
                        safetySettings = safetySettings,
                        thinkingLevel = null,
                        tools = activeTools,
                        emittedText = emittedText,
                        onTextDelta = onTextDelta
                    )
                    if (retry is AttemptResult.ToolCalls && toolExecutor != null) {
                        onToolStatus?.invoke(retry.calls.first().name)
                        workingContents = appendToolRound(workingContents, retry.modelParts, retry.calls, toolExecutor)
                        if (emittedText.isNotEmpty() && !emittedText.last().isWhitespace()) {
                            emittedText.append(' ')
                            onTextDelta(" ")
                        }
                        continue
                    }
                    return retry.toOutcome(emittedAnyText = emittedText.isNotEmpty())
                }
                is AttemptResult.RetryWithoutTools -> {
                    AsisLog.w("Stream model '$model' rejected tools schema; caching and retrying plain text")
                    modelsWithoutTools.add(model)
                    useTools = false
                    val retry = executeStreamRound(
                        apiKey = apiKey,
                        model = model,
                        systemText = systemText,
                        contents = initialContents,
                        safetySettings = safetySettings,
                        thinkingLevel = if (useThinking) thinkingLevelForModel(model) else null,
                        tools = null,
                        emittedText = emittedText,
                        onTextDelta = onTextDelta
                    )
                    return retry.toOutcome(emittedAnyText = emittedText.isNotEmpty())
                }
                is AttemptResult.ToolCalls -> {
                    if (toolExecutor == null || round >= 2) {
                        return if (emittedText.isNotBlank()) {
                            CallOutcome(LlmReply.Text(emittedText.toString().trim()), 200, emittedAnyText = true)
                        } else {
                            CallOutcome(
                                LlmReply.Error(LlmErrorKind.UNKNOWN, "Vượt quá số lượt gọi công cụ cho phép"),
                                emittedAnyText = emittedText.isNotEmpty()
                            )
                        }
                    }
                    onToolStatus?.invoke(outcome.calls.first().name)
                    workingContents = appendToolRound(workingContents, outcome.modelParts, outcome.calls, toolExecutor)
                    if (emittedText.isNotEmpty() && !emittedText.last().isWhitespace()) {
                        emittedText.append(' ')
                        onTextDelta(" ")
                    }
                }
                is AttemptResult.Done -> return outcome.outcome
            }
        }

        return if (emittedText.isNotBlank()) {
            CallOutcome(LlmReply.Text(emittedText.toString().trim()), 200, emittedAnyText = true)
        } else {
            CallOutcome(LlmReply.Error(LlmErrorKind.UNKNOWN, "Không nhận được câu trả lời cuối từ Gemini"))
        }
    }

    private suspend fun executeStreamRound(
        apiKey: String,
        model: String,
        systemText: String,
        contents: List<ContentPayload>,
        safetySettings: List<SafetySetting>?,
        thinkingLevel: String?,
        tools: List<ToolPayload>?,
        emittedText: StringBuilder,
        onTextDelta: suspend (String) -> Unit
    ): AttemptResult = withContext(Dispatchers.IO) {
        val payload = GenerateContentRequest(
            systemInstruction = ContentPayload(
                role = null,
                parts = listOf(PartPayload(text = systemText))
            ),
            contents = contents,
            generationConfig = GenerationConfig(
                temperature = 0.8,
                maxOutputTokens = MAX_OUTPUT_TOKENS,
                thinkingConfig = thinkingLevel?.let { ThinkingConfig(thinkingLevel = it) }
            ),
            safetySettings = safetySettings,
            tools = tools
        )

        val requestBody = json.encodeToString(payload)
            .toRequestBody("application/json; charset=utf-8".toMediaType())

        val request = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/$model:streamGenerateContent?alt=sse")
            .addHeader("x-goog-api-key", apiKey)
            .post(requestBody)
            .build()

        try {
            awaitResponse(request, streamClient).use { response ->
                if (!response.isSuccessful) {
                    val rawBody = response.body?.string().orEmpty()
                    val snippet = rawBody.take(300)
                    AsisLog.w("Gemini stream HTTP ${response.code} ($model): $snippet")
                    if (response.code == 400 && thinkingLevel != null && snippet.contains("thinking", ignoreCase = true)) {
                        return@withContext AttemptResult.RetryWithoutThinking
                    }
                    if (response.code == 400 && tools != null &&
                        (snippet.contains("tool", ignoreCase = true) || snippet.contains("function", ignoreCase = true))
                    ) {
                        return@withContext AttemptResult.RetryWithoutTools
                    }
                    val kind = classifyHttpError(response.code, snippet)
                    val parsedErr = runCatching { json.decodeFromString<GenerateContentResponse>(rawBody).error?.message }.getOrNull()
                    return@withContext AttemptResult.Done(
                        CallOutcome(
                            reply = LlmReply.Error(kind, parsedErr ?: "HTTP ${response.code}: ${snippet.take(120)}"),
                            httpCode = response.code,
                            emittedAnyText = emittedText.isNotEmpty()
                        )
                    )
                }

                val source = response.body?.source()
                    ?: return@withContext AttemptResult.Done(
                        CallOutcome(
                            LlmReply.Error(LlmErrorKind.UNKNOWN, "Không đọc được stream phản hồi từ Gemini"),
                            response.code,
                            emittedAnyText = emittedText.isNotEmpty()
                        )
                    )

                val roundModelParts = mutableListOf<PartPayload>()
                val roundFunctionCalls = mutableListOf<FunctionCallPayload>()
                var blockedReason: String? = null

                while (!source.exhausted()) {
                    val line = source.readUtf8Line() ?: break
                    if (!line.startsWith("data:")) continue
                    val jsonStr = line.removePrefix("data:").trim()
                    if (jsonStr.isEmpty() || jsonStr == "[DONE]") continue
                    val chunk = runCatching { json.decodeFromString<GenerateContentResponse>(jsonStr) }.getOrNull() ?: continue

                    val promptBlock = chunk.promptFeedback?.blockReason
                    if (!promptBlock.isNullOrBlank()) {
                        blockedReason = "Nội dung bị chặn ($promptBlock)"
                        break
                    }
                    val cand = chunk.candidates?.firstOrNull() ?: continue
                    if (cand.finishReason == "SAFETY") {
                        blockedReason = "Phản hồi bị lọc an toàn"
                        break
                    }
                    val parts = cand.content?.parts.orEmpty()
                    for (part in parts) {
                        if (part.functionCall != null) {
                            roundModelParts.add(part)
                            roundFunctionCalls.add(part.functionCall)
                        } else if (part.thought != true && !part.text.isNullOrEmpty()) {
                            roundModelParts.add(part)
                            emittedText.append(part.text)
                            onTextDelta(part.text)
                        }
                    }
                }

                if (blockedReason != null) {
                    return@withContext AttemptResult.Done(
                        CallOutcome(
                            LlmReply.Error(LlmErrorKind.BLOCKED, blockedReason),
                            response.code,
                            emittedAnyText = emittedText.isNotEmpty()
                        )
                    )
                }

                if (roundFunctionCalls.isNotEmpty()) {
                    return@withContext AttemptResult.ToolCalls(
                        modelParts = roundModelParts,
                        calls = roundFunctionCalls
                    )
                }

                val finalStr = emittedText.toString().trim()
                if (finalStr.isNotEmpty()) {
                    AttemptResult.Done(CallOutcome(LlmReply.Text(finalStr), response.code, emittedAnyText = true))
                } else {
                    AttemptResult.Done(
                        CallOutcome(
                            LlmReply.Error(LlmErrorKind.UNKNOWN, "Gemini trả về nội dung rỗng"),
                            response.code,
                            emittedAnyText = false
                        )
                    )
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (io: IOException) {
            if (emittedText.length > 20) {
                AsisLog.w("Gemini stream interrupted after partial reply (${emittedText.length} chars)", io)
                AttemptResult.Done(CallOutcome(LlmReply.Text(emittedText.toString().trim()), 200, emittedAnyText = true))
            } else {
                AsisLog.w("Gemini stream IOException ($model)", io)
                AttemptResult.Done(
                    CallOutcome(
                        LlmReply.Error(LlmErrorKind.NETWORK, io.message ?: "Lỗi kết nối mạng"),
                        emittedAnyText = emittedText.isNotEmpty()
                    )
                )
            }
        } catch (t: Throwable) {
            if (emittedText.length > 20) {
                AttemptResult.Done(CallOutcome(LlmReply.Text(emittedText.toString().trim()), 200, emittedAnyText = true))
            } else {
                AsisLog.e("Gemini stream unexpected error ($model)", t)
                AttemptResult.Done(
                    CallOutcome(
                        LlmReply.Error(LlmErrorKind.UNKNOWN, t.message ?: "Lỗi không xác định"),
                        emittedAnyText = emittedText.isNotEmpty()
                    )
                )
            }
        }
    }

    private suspend fun callModel(
        apiKey: String,
        model: String,
        systemText: String,
        initialContents: List<ContentPayload>,
        safetySettings: List<SafetySetting>?,
        tools: List<ToolPayload>?,
        toolExecutor: ToolExecutor?
    ): CallOutcome {
        var workingContents = initialContents
        var useThinking = model !in modelsWithoutThinking && thinkingLevelForModel(model) != null
        var useTools = tools != null && toolExecutor != null && model !in modelsWithoutTools

        for (round in 0 until 3) {
            val activeTools = if (useTools) tools else null
            when (
                val res = executeRequest(
                    apiKey = apiKey,
                    model = model,
                    systemText = systemText,
                    contents = workingContents,
                    safetySettings = safetySettings,
                    thinkingLevel = if (useThinking) thinkingLevelForModel(model) else null,
                    tools = activeTools
                )
            ) {
                is AttemptResult.RetryWithoutThinking -> {
                    AsisLog.w("Model '$model' rejected thinkingConfig; caching and retrying without it")
                    modelsWithoutThinking.add(model)
                    useThinking = false
                    val retry = executeRequest(
                        apiKey = apiKey,
                        model = model,
                        systemText = systemText,
                        contents = workingContents,
                        safetySettings = safetySettings,
                        thinkingLevel = null,
                        tools = activeTools
                    )
                    if (retry is AttemptResult.ToolCalls && toolExecutor != null) {
                        workingContents = appendToolRound(workingContents, retry.modelParts, retry.calls, toolExecutor)
                        continue
                    }
                    return retry.toOutcome()
                }
                is AttemptResult.RetryWithoutTools -> {
                    AsisLog.w("Model '$model' rejected tools schema; caching and retrying plain text")
                    modelsWithoutTools.add(model)
                    useTools = false
                    val retry = executeRequest(
                        apiKey = apiKey,
                        model = model,
                        systemText = systemText,
                        contents = initialContents,
                        safetySettings = safetySettings,
                        thinkingLevel = if (useThinking) thinkingLevelForModel(model) else null,
                        tools = null
                    )
                    return retry.toOutcome()
                }
                is AttemptResult.ToolCalls -> {
                    if (toolExecutor == null || round >= 2) {
                        return CallOutcome(
                            LlmReply.Error(LlmErrorKind.UNKNOWN, "Vượt quá số lượt gọi công cụ cho phép")
                        )
                    }
                    workingContents = appendToolRound(workingContents, res.modelParts, res.calls, toolExecutor)
                }
                is AttemptResult.Done -> return res.outcome
            }
        }
        return CallOutcome(LlmReply.Error(LlmErrorKind.UNKNOWN, "Không nhận được câu trả lời cuối từ Gemini"))
    }

    private suspend fun appendToolRound(
        workingContents: List<ContentPayload>,
        modelParts: List<PartPayload>,
        calls: List<FunctionCallPayload>,
        toolExecutor: ToolExecutor
    ): List<ContentPayload> {
        val modelTurn = ContentPayload(role = "model", parts = modelParts)
        val responseParts = calls.map { fc ->
            val argMap = fc.args?.entries?.associate { (k, v) ->
                k to ((v as? JsonPrimitive)?.content ?: v.toString())
            }.orEmpty()
            val toolOutput = try {
                toolExecutor(AssistantToolCall(name = fc.name, args = argMap))
            } catch (t: Throwable) {
                AsisLog.w("Tool execution error for ${fc.name}", t)
                "Lỗi thực thi công cụ: ${t.message ?: "không xác định"}"
            }
            PartPayload(
                functionResponse = FunctionResponsePayload(
                    name = fc.name,
                    response = buildJsonObject { put("result", toolOutput) }
                )
            )
        }
        return workingContents + modelTurn + ContentPayload(role = "user", parts = responseParts)
    }

    private suspend fun executeRequest(
        apiKey: String,
        model: String,
        systemText: String,
        contents: List<ContentPayload>,
        safetySettings: List<SafetySetting>?,
        thinkingLevel: String?,
        tools: List<ToolPayload>?
    ): AttemptResult = withContext(Dispatchers.IO) {
        val payload = GenerateContentRequest(
            systemInstruction = ContentPayload(
                role = null,
                parts = listOf(PartPayload(text = systemText))
            ),
            contents = contents,
            generationConfig = GenerationConfig(
                temperature = 0.8,
                maxOutputTokens = MAX_OUTPUT_TOKENS,
                thinkingConfig = thinkingLevel?.let { ThinkingConfig(thinkingLevel = it) }
            ),
            safetySettings = safetySettings,
            tools = tools
        )

        val requestBody = json.encodeToString(payload)
            .toRequestBody("application/json; charset=utf-8".toMediaType())

        val request = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
            .addHeader("x-goog-api-key", apiKey)
            .post(requestBody)
            .build()

        try {
            awaitResponse(request).use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val snippet = rawBody.take(300)
                    AsisLog.w("Gemini HTTP ${response.code} ($model): $snippet")
                    if (response.code == 400 && thinkingLevel != null && snippet.contains("thinking", ignoreCase = true)) {
                        return@withContext AttemptResult.RetryWithoutThinking
                    }
                    if (response.code == 400 && tools != null &&
                        (snippet.contains("tool", ignoreCase = true) || snippet.contains("function", ignoreCase = true))
                    ) {
                        return@withContext AttemptResult.RetryWithoutTools
                    }
                    val kind = classifyHttpError(response.code, snippet)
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

                val candidateParts = firstCandidate.content?.parts.orEmpty()
                val functionCalls = candidateParts.mapNotNull { it.functionCall }
                if (functionCalls.isNotEmpty()) {
                    return@withContext AttemptResult.ToolCalls(
                        modelParts = candidateParts,
                        calls = functionCalls
                    )
                }

                val text = candidateParts
                    .filter { it.thought != true }
                    .mapNotNull { it.text }
                    .joinToString(" ")
                    .trim()

                return@withContext if (text.isNotEmpty()) {
                    AttemptResult.Done(CallOutcome(LlmReply.Text(text), response.code))
                } else {
                    AttemptResult.Done(
                        CallOutcome(LlmReply.Error(LlmErrorKind.UNKNOWN, "Gemini trả về nội dung rỗng"), response.code)
                    )
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (io: IOException) {
            AsisLog.w("Gemini network IOException ($model)", io)
            AttemptResult.Done(CallOutcome(LlmReply.Error(LlmErrorKind.NETWORK, io.message ?: "Lỗi kết nối mạng")))
        } catch (t: Throwable) {
            AsisLog.e("Gemini unexpected error ($model)", t)
            AttemptResult.Done(CallOutcome(LlmReply.Error(LlmErrorKind.UNKNOWN, t.message ?: "Lỗi không xác định")))
        }
    }

    private fun classifyHttpError(code: Int, snippet: String): LlmErrorKind {
        return when {
            code == 401 || code == 403 -> LlmErrorKind.AUTH
            code == 400 && snippet.contains("API key", ignoreCase = true) -> LlmErrorKind.AUTH
            code == 429 -> LlmErrorKind.RATE_LIMIT
            code in 500..599 -> LlmErrorKind.SERVER
            else -> LlmErrorKind.UNKNOWN
        }
    }

    private suspend fun awaitResponse(request: Request, httpClient: OkHttpClient = client): Response =
        suspendCancellableCoroutine { cont ->
            val call = httpClient.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) {
                        cont.resume(response)
                    } else {
                        response.close()
                    }
                }
            })
        }

    private data class CallOutcome(
        val reply: LlmReply,
        val httpCode: Int? = null,
        val emittedAnyText: Boolean = false
    ) {
        fun shouldRetrySameModel(): Boolean {
            return httpCode in setOf(500, 502, 503, 504) ||
                (reply as? LlmReply.Error)?.kind == LlmErrorKind.NETWORK
        }

        fun shouldTryFallback(): Boolean {
            return httpCode in setOf(404, 429, 500, 502, 503, 504) ||
                (reply as? LlmReply.Error)?.kind == LlmErrorKind.NETWORK
        }
    }

    private sealed interface AttemptResult {
        data object RetryWithoutThinking : AttemptResult
        data object RetryWithoutTools : AttemptResult
        data class ToolCalls(val modelParts: List<PartPayload>, val calls: List<FunctionCallPayload>) : AttemptResult
        data class Done(val outcome: CallOutcome) : AttemptResult

        fun toOutcome(emittedAnyText: Boolean = false): CallOutcome = when (this) {
            is Done -> outcome
            RetryWithoutThinking, RetryWithoutTools, is ToolCalls ->
                CallOutcome(
                    LlmReply.Error(LlmErrorKind.UNKNOWN, "Lỗi cấu hình model"),
                    emittedAnyText = emittedAnyText
                )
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
        val safetySettings: List<SafetySetting>? = null,
        val tools: List<ToolPayload>? = null
    )

    @Serializable
    private data class ToolPayload(
        val functionDeclarations: List<FunctionDeclarationPayload>
    )

    @Serializable
    private data class FunctionDeclarationPayload(
        val name: String,
        val description: String,
        val parameters: SchemaPayload? = null
    )

    @Serializable
    private data class SchemaPayload(
        val type: String,
        val properties: Map<String, PropertySchemaPayload>,
        val required: List<String> = emptyList()
    )

    @Serializable
    private data class PropertySchemaPayload(
        val type: String,
        val description: String
    )

    @Serializable
    private data class ContentPayload(
        val role: String? = null,
        val parts: List<PartPayload>
    )

    @Serializable
    private data class PartPayload(
        val text: String? = null,
        val thought: Boolean? = null,
        val inlineData: InlineDataPayload? = null,
        val functionCall: FunctionCallPayload? = null,
        val functionResponse: FunctionResponsePayload? = null,
        val thoughtSignature: String? = null
    )

    @Serializable
    private data class InlineDataPayload(
        val mimeType: String,
        val data: String
    )

    @Serializable
    private data class FunctionCallPayload(
        val name: String,
        val args: JsonObject? = null
    )

    @Serializable
    private data class FunctionResponsePayload(
        val name: String,
        val response: JsonObject
    )

    @Serializable
    private data class GenerationConfig(
        val temperature: Double,
        val maxOutputTokens: Int,
        val thinkingConfig: ThinkingConfig? = null
    )

    @Serializable
    private data class ThinkingConfig(
        val thinkingLevel: String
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
        private const val TOTAL_DEADLINE_MS = 26_000L
        private const val MIN_RETRY_REMAINING_MS = 7_000L
        private const val MIN_FALLBACK_REMAINING_MS = 5_000L
        private const val MAX_OUTPUT_TOKENS = 768

        internal val STATIC_FALLBACK_MODELS = listOf(
            "gemini-3.5-flash-lite",
            "gemini-4-hydrogen",
            "gemini-3.8-flash",
            "gemini-flash-lite-latest",
            "gemini-flash-latest"
        )

        internal fun thinkingLevelForModel(model: String): String? {
            val low = model.trim().lowercase()
            return when {
                low.contains("3.5-flash-lite") ||
                    low.contains("3.1-flash-lite") ||
                    low.contains("3.6-flash") ||
                    low.contains("3-flash") -> "MINIMAL"
                low.startsWith("gemini-4") ||
                    low.contains("3.8-flash") ||
                    low.contains("3.1-pro") ||
                    low.contains("3-pro") -> "LOW"
                else -> null
            }
        }

        internal fun isDeprecatedOrInvalidModel(model: String): Boolean {
            val low = model.trim().lowercase()
            return low == "gemini-3.8-flash-lite" ||
                low.startsWith("gemini-2.5-") ||
                low.startsWith("gemini-2.0-") ||
                low.startsWith("gemini-1.5-")
        }

        internal fun resolveFallbackCandidates(
            primaryModel: String,
            remoteFallbacks: List<String>,
            cachedModels: List<String> = emptyList()
        ): List<String> {
            return (remoteFallbacks + cachedModels + STATIC_FALLBACK_MODELS)
                .map { it.trim() }
                .filter { it.isNotEmpty() && it != primaryModel && !isDeprecatedOrInvalidModel(it) }
                .distinct()
                .take(2)
        }

        private val CHILD_SAFETY_SETTINGS = listOf(
            SafetySetting("HARM_CATEGORY_HARASSMENT", "BLOCK_LOW_AND_ABOVE"),
            SafetySetting("HARM_CATEGORY_HATE_SPEECH", "BLOCK_LOW_AND_ABOVE"),
            SafetySetting("HARM_CATEGORY_SEXUALLY_EXPLICIT", "BLOCK_LOW_AND_ABOVE"),
            SafetySetting("HARM_CATEGORY_DANGEROUS_CONTENT", "BLOCK_LOW_AND_ABOVE")
        )
    }
}
