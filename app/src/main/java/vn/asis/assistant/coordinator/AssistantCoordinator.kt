package vn.asis.assistant.coordinator

import android.graphics.Bitmap
import android.speech.SpeechRecognizer
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import vn.asis.assistant.AppContainer
import vn.asis.assistant.brain.AssistantToolExecutor
import vn.asis.assistant.overlay.BubbleOverlayController
import vn.asis.core.brain.ConversationContext
import vn.asis.core.brain.LlmErrorKind
import vn.asis.core.brain.LlmReply
import vn.asis.core.brain.SpeechText
import vn.asis.core.common.AsisLog
import vn.asis.core.common.AssistantState
import vn.asis.core.common.ChatTurn
import vn.asis.core.common.Expression
import vn.asis.core.common.MemberProfile
import vn.asis.core.voice.SttEvent
import java.io.ByteArrayOutputStream
import java.util.Locale

class AssistantCoordinator(
    private val container: AppContainer,
    private val controller: BubbleOverlayController,
    private val scope: CoroutineScope,
    private val toolExecutor: AssistantToolExecutor? = null,
    private val isMicReady: () -> Boolean,
    private val requestActivation: () -> Unit,
    private val onNotificationTextChanged: (String) -> Unit
) {
    private val _state = MutableStateFlow(AssistantState.IDLE)
    val state: StateFlow<AssistantState> = _state.asStateFlow()

    private var activeJob: Job? = null
    private var sleepJob: Job? = null
    private var summaryJob: Job? = null
    private var activeRunId: Long = 0L
    private val lastGreetByMember = HashMap<Long, Long>()

    fun setInactiveMode() {
        activeRunId++
        activeJob?.cancel()
        sleepJob?.cancel()
        container.ttsRegistry.stop()
        _state.value = AssistantState.INACTIVE
        controller.setInactive(true)
        controller.setExpression(Expression.SLEEPY)
        onNotificationTextChanged("Chạm bong bóng để kích hoạt micro")
    }

    fun markMicReady() {
        controller.setInactive(false)
        if (_state.value == AssistantState.INACTIVE) {
            setIdle()
        } else {
            scheduleSleepTimer()
        }
    }

    fun onBubbleTap() {
        if (_state.value == AssistantState.INACTIVE || !isMicReady()) {
            controller.showText("Đang kích hoạt micro…", 5000L)
            requestActivation()
            return
        }

        when (_state.value) {
            AssistantState.IDLE, AssistantState.ERROR -> startListening()
            AssistantState.LISTENING -> container.sttProvider.stop()
            AssistantState.THINKING, AssistantState.SPEAKING -> {
                container.ttsRegistry.stop()
                startListening()
            }
            AssistantState.INACTIVE -> requestActivation()
        }
    }

    private fun startListening() {
        val runId = ++activeRunId
        activeJob?.cancel()
        sleepJob?.cancel()
        _state.value = AssistantState.LISTENING
        controller.setInactive(false)
        controller.setExpression(Expression.LISTENING)
        onNotificationTextChanged("Đang nghe bạn nói…")
        controller.showText("Đang chuẩn bị micro…", 5000L)

        activeJob = scope.launch {
            try {
                var recognizedText: String? = null
                var errorEvent: SttEvent.Error? = null
                var finalEmpty = false
                var lastPartialText = ""

                // Only time out the STT listening phase — never wrap Gemini + TTS playback inside this timeout!
                val listenCompleted = withTimeoutOrNull(12_000L) {
                    container.sttProvider.listen(Locale("vi", "VN")).collect { event ->
                        when (event) {
                            SttEvent.Ready -> controller.showText("Mình đang nghe…", 5000L)
                            is SttEvent.Partial -> {
                                lastPartialText = event.text
                                controller.showText(event.text, 5000L)
                            }
                            is SttEvent.RmsChanged -> controller.setRms(event.rmsDb)
                            is SttEvent.Final -> {
                                val text = event.text.trim()
                                if (text.isEmpty()) {
                                    finalEmpty = true
                                } else {
                                    recognizedText = text
                                }
                            }
                            is SttEvent.Error -> {
                                errorEvent = event
                            }
                        }
                    }
                    true
                }

                if (listenCompleted == null && recognizedText == null && errorEvent == null && !finalEmpty) {
                    container.sttProvider.stop()
                    if (lastPartialText.isNotBlank()) {
                        recognizedText = lastPartialText.trim()
                    } else {
                        controller.showText("Hết thời gian nghe rồi, bạn chạm lại nhé", 5000L)
                        setIdle()
                        return@launch
                    }
                }

                when {
                    recognizedText != null -> handleUserText(recognizedText!!)
                    errorEvent != null -> handleSttError(errorEvent!!.code, errorEvent!!.message)
                    else -> {
                        controller.showText("Mình chưa nghe rõ, bạn nói lại nhé", 5000L)
                        setIdle()
                    }
                }
            } finally {
                withContext(NonCancellable) {
                    if (activeRunId == runId && _state.value != AssistantState.IDLE && _state.value != AssistantState.INACTIVE) {
                        AsisLog.w("Coordinator resetting stuck state ${_state.value} -> IDLE in finally")
                        setIdle()
                    }
                }
            }
        }
    }

    fun startCameraQuestion(capturePhoto: suspend () -> Bitmap?) {
        val runId = ++activeRunId
        activeJob?.cancel()
        sleepJob?.cancel()
        container.ttsRegistry.stop()
        _state.value = AssistantState.THINKING
        controller.setInactive(false)
        controller.setExpression(Expression.THINKING)
        onNotificationTextChanged("Đang mở Camera hỏi bài…")
        controller.showText("Hãy hướng camera sau vào trang sách hoặc đồ vật cần hỏi…", 5000L)

        activeJob = scope.launch {
            var capturedBitmap: Bitmap? = null
            try {
                delay(800L)
                capturedBitmap = capturePhoto()
                if (capturedBitmap == null) {
                    controller.showText("Không chụp được ảnh từ camera, bạn thử lại nhé", 5000L)
                    setIdle()
                    return@launch
                }

                val jpegBase64 = withContext(Dispatchers.Default) {
                    encodeBitmapToJpegBase64(capturedBitmap)
                }
                capturedBitmap.recycle()
                capturedBitmap = null

                var question = "Hãy xem bức ảnh này và giải thích hoặc hướng dẫn ngắn gọn bằng tiếng Việt dễ hiểu."
                if (isMicReady()) {
                    _state.value = AssistantState.LISTENING
                    controller.setExpression(Expression.LISTENING)
                    controller.showText("Đã chụp ảnh! Bạn muốn hỏi gì về ảnh này?", 5000L)
                    onNotificationTextChanged("Đang nghe câu hỏi về ảnh…")

                    var recognizedText: String? = null
                    var lastPartialText = ""
                    val listenCompleted = withTimeoutOrNull(10_000L) {
                        container.sttProvider.listen(Locale("vi", "VN")).collect { event ->
                            when (event) {
                                is SttEvent.Partial -> {
                                    lastPartialText = event.text
                                    controller.showText(event.text, 5000L)
                                }
                                is SttEvent.RmsChanged -> controller.setRms(event.rmsDb)
                                is SttEvent.Final -> {
                                    recognizedText = event.text.trim().ifEmpty { null }
                                }
                                is SttEvent.Error -> Unit
                                SttEvent.Ready -> Unit
                            }
                        }
                        true
                    }
                    if (listenCompleted == null && recognizedText == null) {
                        container.sttProvider.stop()
                        recognizedText = lastPartialText.trim().ifEmpty { null }
                    }
                    if (!recognizedText.isNullOrBlank()) {
                        question = recognizedText!!
                    }
                }

                handleUserText(question, jpegBase64 = jpegBase64)
            } finally {
                capturedBitmap?.recycle()
                withContext(NonCancellable) {
                    if (activeRunId == runId && _state.value != AssistantState.IDLE && _state.value != AssistantState.INACTIVE) {
                        setIdle()
                    }
                }
            }
        }
    }

    private fun encodeBitmapToJpegBase64(bitmap: Bitmap): String {
        val maxDim = 1024
        val w = bitmap.width
        val h = bitmap.height
        val scaled = if (w > maxDim || h > maxDim) {
            val scale = maxDim.toFloat() / maxOf(w, h).toFloat()
            Bitmap.createScaledBitmap(bitmap, (w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1), true)
        } else {
            bitmap
        }
        return try {
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 80, out)
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } finally {
            if (scaled !== bitmap) {
                scaled.recycle()
            }
        }
    }

    private suspend fun buildConversationContext(profile: MemberProfile): ConversationContext {
        val history = container.chatRepository.recentTurns(profile.id, 20)
        val memoryNotes = if (profile.id > 0L) {
            container.memoryDao.notes(profile.id, 15).map { it.content }
        } else {
            emptyList()
        }
        val summaryText = if (profile.id > 0L) {
            container.memoryDao.summary(profile.id)?.summary
        } else {
            null
        }
        val rc = container.remoteConfigManager.config.value
        val extraRules = if (profile.mode == vn.asis.core.common.AppMode.ADULT) {
            rc.extraAdultPromptRules
        } else {
            rc.extraChildPromptRules
        }
        return ConversationContext(
            profile = profile,
            history = history,
            memoryNotes = memoryNotes,
            summary = summaryText,
            extraPromptRules = extraRules.takeIf { it.isNotBlank() }
        )
    }

    private suspend fun handleUserText(text: String, jpegBase64: String? = null) {
        _state.value = AssistantState.THINKING
        controller.setExpression(Expression.THINKING)
        controller.showText(if (jpegBase64 != null) "📷 $text" else "Bạn: $text", 5000L)
        onNotificationTextChanged("Đang suy nghĩ câu trả lời…")

        val profile = container.profileResolver.currentProfile()
        val context = buildConversationContext(profile)
        val reply = when {
            jpegBase64 != null -> container.geminiBrain.replyWithImage(context, text, jpegBase64)
            toolExecutor != null -> container.geminiBrain.replyWithTools(
                context = context,
                userText = text,
                tools = toolExecutor.declarations(),
                toolExecutor = { call -> toolExecutor.execute(call) }
            )
            else -> container.geminiBrain.reply(context, text)
        }

        when (reply) {
            is LlmReply.Text -> {
                val clean = SpeechText.sanitize(reply.text).ifEmpty { reply.text.trim() }
                container.chatRepository.append(profile.id, ChatTurn.Role.USER, text)
                container.chatRepository.append(profile.id, ChatTurn.Role.MODEL, clean)

                if (profile.id > 0L) {
                    summaryJob?.cancel()
                    summaryJob = scope.launch {
                        delay(SUMMARY_IDLE_DELAY_MS)
                        container.memoryManager.summarize(profile.id)
                    }
                }

                _state.value = AssistantState.SPEAKING
                controller.setExpression(Expression.SPEAKING)
                controller.showText(clean, 5000L)
                onNotificationTextChanged("Đang trả lời…")

                container.androidTts.speechRate = container.settings.speechRate.first()
                container.ttsRegistry.speak(clean)

                controller.setExpression(Expression.HAPPY)
                delay(300L)
                setIdle()
            }
            is LlmReply.Error -> {
                val fallbackMsg = when (reply.kind) {
                    LlmErrorKind.NO_KEY -> "Bạn chưa nhập khóa Gemini. Nhấn giữ bong bóng rồi chọn Cài đặt để nhập nhé."
                    LlmErrorKind.NETWORK -> "Mạng đang chập chờn, bạn kiểm tra kết nối giúp mình nhé."
                    LlmErrorKind.AUTH -> "Khóa Gemini hình như chưa đúng, bạn kiểm tra lại trong Cài đặt nhé."
                    LlmErrorKind.RATE_LIMIT -> "Mình đang hơi quá tải, chờ một chút rồi hỏi lại nhé."
                    LlmErrorKind.BLOCKED -> "Chuyện này mình không nói được, mình nói chuyện khác nhé."
                    LlmErrorKind.SERVER, LlmErrorKind.UNKNOWN -> "Có lỗi xảy ra, bạn thử lại sau nhé."
                }
                AsisLog.w("Gemini reply error kind=${reply.kind}: ${reply.message}")
                _state.value = AssistantState.ERROR
                controller.setExpression(Expression.SAD)
                controller.showText(fallbackMsg, 5000L)
                onNotificationTextChanged("Gặp sự cố kết nối")

                container.androidTts.speechRate = container.settings.speechRate.first()
                container.ttsRegistry.speak(fallbackMsg)
                delay(500L)
                setIdle()
            }
        }
    }

    private suspend fun handleSttError(code: Int, message: String) {
        AsisLog.w("STT error code=$code recognizer=${container.sttProvider.currentRecognizerName()} msg=$message")
        val display = when (code) {
            SpeechRecognizer.ERROR_NO_MATCH,
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Mình chưa nghe rõ, bạn chạm và nói lại nhé"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Ứng dụng chưa có quyền Micro, hãy cấp quyền trong app nhé"
            SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Mạng không ổn định nên chưa nhận dạng được giọng nói"
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
            SpeechRecognizer.ERROR_SERVER,
            SpeechRecognizer.ERROR_CLIENT -> "Bộ nhận dạng chưa hỗ trợ tiếng Việt, mình sẽ thử bộ khác, bạn chạm lại nhé"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Micro đang bận, bạn thử chạm lại sau một giây nhé"
            else -> message
        }
        _state.value = AssistantState.ERROR
        controller.setExpression(Expression.SAD)
        controller.showText(display, 5000L)
        delay(500L)
        setIdle()
    }

    private fun setIdle() {
        _state.value = AssistantState.IDLE
        controller.setExpression(Expression.NORMAL)
        onNotificationTextChanged("Chạm bong bóng để nói")
        scheduleSleepTimer()
    }

    private fun scheduleSleepTimer() {
        sleepJob?.cancel()
        sleepJob = scope.launch {
            delay(5 * 60 * 1000L)
            if (_state.value == AssistantState.IDLE) {
                controller.setExpression(Expression.SLEEPY)
            }
        }
    }

    private suspend fun speakAndReturnToIdle(
        expression: Expression,
        subtitle: String,
        notificationText: String,
        spokenText: String
    ) {
        val runId = ++activeRunId
        try {
            _state.value = AssistantState.SPEAKING
            controller.setExpression(expression)
            controller.showText(subtitle, 5000L)
            onNotificationTextChanged(notificationText)

            container.androidTts.speechRate = container.settings.speechRate.first()
            container.ttsRegistry.speak(spokenText)

            delay(300L)
        } finally {
            withContext(NonCancellable) {
                if (activeRunId == runId && _state.value != AssistantState.IDLE && _state.value != AssistantState.INACTIVE) {
                    setIdle()
                }
            }
        }
    }

    suspend fun remindBlink() {
        val current = _state.value
        if (current != AssistantState.IDLE && current != AssistantState.ERROR) {
            return
        }
        val profile = container.profileResolver.currentProfile()
        val msg = "${profile.honorific} ơi, nhìn màn hình lâu rồi đó, hãy chớp mắt và nhìn ra xa vài giây cho đỡ mỏi mắt nhé!"
        AsisLog.i("Triggering blink reminder")
        speakAndReturnToIdle(
            expression = Expression.REMINDING,
            subtitle = msg,
            notificationText = "Nhắc nhở bảo vệ mắt…",
            spokenText = msg
        )
    }

    suspend fun remindAppBlocked(appLabel: String) {
        val current = _state.value
        if (current != AssistantState.IDLE && current != AssistantState.ERROR) {
            return
        }
        val profile = container.profileResolver.currentProfile()
        val msg = "${profile.honorific} ơi, ứng dụng $appLabel đang tạm khóa ở chế độ Trẻ em. Mình ra màn hình chính chơi trò khác nhé!"
        AsisLog.i("Triggering blocked app reminder for $appLabel")
        speakAndReturnToIdle(
            expression = Expression.REMINDING,
            subtitle = msg,
            notificationText = "Đang nhắc bảo vệ chế độ Trẻ em…",
            spokenText = msg
        )
    }

    suspend fun speakCustomMessage(message: String) {
        val clean = message.trim()
        if (clean.isEmpty()) return
        val current = _state.value
        if (current == AssistantState.LISTENING || current == AssistantState.THINKING) {
            return
        }
        if (current == AssistantState.SPEAKING) {
            container.ttsRegistry.stop()
        }
        AsisLog.i("Speaking remote parent message")
        speakAndReturnToIdle(
            expression = Expression.REMINDING,
            subtitle = "Phụ huynh nhắn: $clean",
            notificationText = "Đang đọc tin nhắn phụ huynh…",
            spokenText = clean
        )
    }

    suspend fun remindScheduled(note: String) {
        val current = _state.value
        if (current == AssistantState.LISTENING || current == AssistantState.THINKING) {
            return
        }
        if (current == AssistantState.SPEAKING) {
            container.ttsRegistry.stop()
        }
        val profile = container.profileResolver.currentProfile()
        val msg = "${profile.honorific} ơi, đến giờ hẹn rồi: $note"
        AsisLog.i("Triggering scheduled voice reminder: $note")
        speakAndReturnToIdle(
            expression = Expression.REMINDING,
            subtitle = "⏰ $note",
            notificationText = "Nhắc hẹn giờ…",
            spokenText = msg
        )
    }

    suspend fun greet(profile: MemberProfile) {
        if (profile.id <= 0L) return
        val current = _state.value
        if (current != AssistantState.IDLE && current != AssistantState.ERROR) {
            return
        }
        val now = System.currentTimeMillis()
        val last = lastGreetByMember[profile.id] ?: 0L
        if (now - last < GREET_COOLDOWN_MS) {
            return
        }
        lastGreetByMember[profile.id] = now

        val msg = "Chào ${profile.honorific}! ${profile.assistantSelfPronoun} nhận ra ${profile.honorific} rồi nè."
        AsisLog.i("Greeting recognized member id=${profile.id} name=${profile.name}")
        speakAndReturnToIdle(
            expression = Expression.HAPPY,
            subtitle = msg,
            notificationText = "Đang chào ${profile.honorific}…",
            spokenText = msg
        )
    }

    fun destroy() {
        activeJob?.cancel()
        sleepJob?.cancel()
        summaryJob?.cancel()
        container.sttProvider.stop()
        container.ttsRegistry.stop()
    }

    companion object {
        private const val SUMMARY_IDLE_DELAY_MS = 2 * 60 * 1000L
        private const val GREET_COOLDOWN_MS = 30 * 60 * 1000L
    }
}
