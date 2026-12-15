package vn.asis.core.voice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import vn.asis.core.common.AsisLog
import java.util.Locale
import kotlin.coroutines.resume

class AndroidSttProvider(
    private val context: Context
) : SttProvider {

    override val id: String = "android"

    private data class Candidate(
        val component: ComponentName?,
        val label: String
    )

    private val candidates = listOf(
        Candidate(null, "Mặc định hệ thống"),
        Candidate(
            ComponentName(
                "com.google.android.tts",
                "com.google.android.apps.speech.tts.googletts.service.GoogleTTSRecognitionService"
            ),
            "Google TTS Recognition"
        ),
        Candidate(
            ComponentName(
                "com.google.android.as",
                "com.google.android.apps.miphone.aiai.app.AiAiSpeechRecognitionService"
            ),
            "Android System Intelligence"
        )
    )

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var candidateIndex = 0

    @Volatile
    private var activeRecognizer: SpeechRecognizer? = null

    @Volatile
    private var activeStopFallback: (() -> Unit)? = null

    fun isAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(context)

    fun currentRecognizerName(): String = candidates[candidateIndex].label

    override fun listen(locale: Locale, preferOffline: Boolean): Flow<SttEvent> = callbackFlow {
        activeRecognizer?.let { leftover ->
            AsisLog.w("STT cleaning up leftover activeRecognizer before new listen")
            runCatching { leftover.cancel() }
            runCatching { leftover.destroy() }
            activeRecognizer = null
        }
        activeStopFallback = null

        val candidate = candidates[candidateIndex]
        AsisLog.i("STT start listening with [${candidate.label}] (${locale.toLanguageTag()}, offline=$preferOffline)")

        val recognizer = try {
            if (candidate.component == null) {
                SpeechRecognizer.createSpeechRecognizer(context)
            } else {
                SpeechRecognizer.createSpeechRecognizer(context, candidate.component)
            }
        } catch (t: Throwable) {
            AsisLog.e("Cannot create SpeechRecognizer [${candidate.label}]", t)
            rotateCandidate()
            trySend(SttEvent.Error(SpeechRecognizer.ERROR_CLIENT, "Không khởi tạo được bộ nhận dạng (${candidate.label}), đổi bộ nhận dạng, thử lại"))
            close()
            return@callbackFlow
        }

        activeRecognizer = recognizer
        var receivedReady = false
        var lastPartial = ""
        var finished = false
        var silenceRunnable: Runnable? = null
        var endFallbackRunnable: Runnable? = null
        var stopFallbackRunnable: Runnable? = null

        fun cancelPendingRunnables() {
            silenceRunnable?.let { mainHandler.removeCallbacks(it) }
            silenceRunnable = null
            endFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
            endFallbackRunnable = null
            stopFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
            stopFallbackRunnable = null
        }

        fun emitFinalOnce(text: String) {
            if (finished) return
            finished = true
            cancelPendingRunnables()
            if (activeRecognizer === recognizer) {
                activeStopFallback = null
            }
            trySend(SttEvent.Final(text.trim()))
            close()
        }

        activeStopFallback = {
            if (!finished) {
                cancelPendingRunnables()
                val fallback = Runnable {
                    if (!finished) {
                        AsisLog.i("STT stop fallback emitting '$lastPartial'")
                        emitFinalOnce(lastPartial)
                    }
                }
                stopFallbackRunnable = fallback
                mainHandler.postDelayed(fallback, 700L)
            }
        }

        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                receivedReady = true
                trySend(SttEvent.Ready)
            }

            override fun onBeginningOfSpeech() = Unit

            override fun onRmsChanged(rmsdB: Float) {
                trySend(SttEvent.RmsChanged(rmsdB))
            }

            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() {
                if (finished) return
                endFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
                val delayMs = if (lastPartial.isNotBlank()) 900L else 3000L
                val fallback = Runnable {
                    if (!finished) {
                        AsisLog.i("STT endOfSpeech fallback emitting '$lastPartial'")
                        emitFinalOnce(lastPartial)
                    }
                }
                endFallbackRunnable = fallback
                mainHandler.postDelayed(fallback, delayMs)
            }

            override fun onError(error: Int) {
                if (finished) return
                if (lastPartial.isNotBlank() && error in setOf(
                        SpeechRecognizer.ERROR_NO_MATCH,
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
                        SpeechRecognizer.ERROR_CLIENT
                    )
                ) {
                    AsisLog.i("STT error=$error with non-empty partial; using lastPartial")
                    emitFinalOnce(lastPartial)
                    return
                }
                finished = true
                cancelPendingRunnables()
                if (activeRecognizer === recognizer) {
                    activeStopFallback = null
                }
                val baseMsg = errorMessage(error)
                val shouldSwitch = !receivedReady && error in setOf(
                    SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                    SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
                    SpeechRecognizer.ERROR_SERVER,
                    SpeechRecognizer.ERROR_CLIENT
                )
                if (shouldSwitch) {
                    rotateCandidate()
                }
                val finalMsg = if (shouldSwitch) "$baseMsg — đổi bộ nhận dạng, thử lại" else baseMsg
                AsisLog.w("STT error=$error ($baseMsg) on [${candidate.label}], ready=$receivedReady")
                trySend(SttEvent.Error(error, finalMsg))
                close()
            }

            override fun onResults(results: Bundle?) {
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                val finalText = text.ifEmpty { lastPartial }
                AsisLog.d("STT final: '$finalText'")
                emitFinalOnce(finalText)
            }

            override fun onPartialResults(partialResults: Bundle?) {
                if (finished) return
                val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (text.isNotEmpty()) {
                    val changed = text != lastPartial
                    lastPartial = text
                    if (changed) {
                        trySend(SttEvent.Partial(text))

                        cancelPendingRunnables()
                        val silenceCommit = Runnable {
                            if (finished) return@Runnable
                            runCatching { recognizer.stopListening() }
                            val commitFallback = Runnable {
                                if (!finished && lastPartial.isNotBlank()) {
                                    AsisLog.i("STT silence auto-commit emitting partial")
                                    emitFinalOnce(lastPartial)
                                }
                            }
                            endFallbackRunnable = commitFallback
                            mainHandler.postDelayed(commitFallback, 700L)
                        }
                        silenceRunnable = silenceCommit
                        mainHandler.postDelayed(silenceCommit, 2000L)
                    }
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        try {
            recognizer.startListening(createIntent(locale, preferOffline))
        } catch (t: Throwable) {
            finished = true
            cancelPendingRunnables()
            if (activeRecognizer === recognizer) {
                activeStopFallback = null
            }
            AsisLog.e("startListening failed on [${candidate.label}]", t)
            rotateCandidate()
            trySend(SttEvent.Error(SpeechRecognizer.ERROR_CLIENT, "Không thể bật nhận dạng giọng nói, thử lại"))
            close()
        }

        awaitClose {
            cancelPendingRunnables()
            if (activeRecognizer === recognizer) {
                activeRecognizer = null
                activeStopFallback = null
            }
            try {
                recognizer.cancel()
            } catch (_: Throwable) {
            }
            try {
                recognizer.destroy()
            } catch (_: Throwable) {
            }
        }
    }.flowOn(Dispatchers.Main)

    override fun stop() {
        val action = Runnable {
            try {
                activeRecognizer?.stopListening()
                activeStopFallback?.invoke()
                Unit
            } catch (t: Throwable) {
                AsisLog.w("STT stopListening error", t)
                activeStopFallback?.invoke()
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action.run()
        } else {
            mainHandler.post(action)
        }
    }

    suspend fun checkVietnameseSupport(): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return if (isAvailable()) "Khả dụng (Android < 13 không kiểm tra chi tiết)" else "Không khả dụng"
        }
        return withContext(Dispatchers.Main) {
            if (!isAvailable()) return@withContext "Thiết bị không có dịch vụ nhận dạng giọng nói"
            val candidate = candidates[candidateIndex]
            val recognizer = try {
                if (candidate.component == null) {
                    SpeechRecognizer.createSpeechRecognizer(context)
                } else {
                    SpeechRecognizer.createSpeechRecognizer(context, candidate.component)
                }
            } catch (t: Throwable) {
                AsisLog.w("checkVietnameseSupport create recognizer failed", t)
                return@withContext "Không kiểm tra được (${candidate.label})"
            }
            try {
                val intent = createIntent(Locale("vi", "VN"))
                val result = withTimeoutOrNull(4000L) {
                    suspendCancellableCoroutine<String> { cont ->
                        recognizer.checkRecognitionSupport(
                            intent,
                            ContextCompat.getMainExecutor(context),
                            object : RecognitionSupportCallback {
                                override fun onSupportResult(support: RecognitionSupport) {
                                    val installed = support.installedOnDeviceLanguages
                                    val supported = support.supportedOnDeviceLanguages
                                    val pending = support.pendingOnDeviceLanguages
                                    val online = support.onlineLanguages
                                    val desc = when {
                                        installed.any { it.startsWith("vi", ignoreCase = true) } ->
                                            "Đã cài gói offline vi-VN (${candidate.label})"
                                        pending.any { it.startsWith("vi", ignoreCase = true) } ->
                                            "Đang tải gói tiếng Việt (${candidate.label})"
                                        supported.any { it.startsWith("vi", ignoreCase = true) } ->
                                            "Hỗ trợ offline, chưa tải gói vi-VN (${candidate.label})"
                                        online.any { it.startsWith("vi", ignoreCase = true) } ->
                                            "Hỗ trợ nhận dạng online vi-VN (${candidate.label})"
                                        else ->
                                            "Không thấy vi-VN trong ${candidate.label}"
                                    }
                                    if (cont.isActive) cont.resume(desc)
                                }

                                override fun onError(error: Int) {
                                    if (cont.isActive) cont.resume("Không kiểm tra được (mã $error)")
                                }
                            }
                        )
                    }
                }
                result ?: "Kiểm tra quá thời gian (${candidate.label})"
            } catch (t: Throwable) {
                AsisLog.w("checkRecognitionSupport error", t)
                "Lỗi kiểm tra: ${t.message ?: "không rõ"}"
            } finally {
                try {
                    recognizer.destroy()
                } catch (_: Throwable) {
                }
            }
        }
    }

    fun triggerVietnameseDownload(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        return try {
            val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
            recognizer.triggerModelDownload(createIntent(Locale("vi", "VN")))
            mainHandler.postDelayed({
                try {
                    recognizer.destroy()
                } catch (_: Throwable) {
                }
            }, 3000L)
            true
        } catch (t: Throwable) {
            AsisLog.w("triggerModelDownload failed", t)
            false
        }
    }

    private fun rotateCandidate() {
        candidateIndex = (candidateIndex + 1) % candidates.size
        AsisLog.i("STT switched candidate to [${candidates[candidateIndex].label}]")
    }

    private fun createIntent(locale: Locale, preferOffline: Boolean = false): Intent {
        val tag = locale.toLanguageTag()
        return Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, tag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            if (preferOffline) {
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            }
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 600L)
        }
    }

    private fun errorMessage(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Hết thời gian kết nối mạng"
        SpeechRecognizer.ERROR_NETWORK -> "Lỗi kết nối mạng"
        SpeechRecognizer.ERROR_AUDIO -> "Lỗi thu âm thanh"
        SpeechRecognizer.ERROR_SERVER -> "Lỗi máy chủ nhận dạng"
        SpeechRecognizer.ERROR_CLIENT -> "Lỗi bộ nhận dạng trên máy"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Không nghe thấy tiếng nói"
        SpeechRecognizer.ERROR_NO_MATCH -> "Không nhận diện được lời nói"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Bộ nhận dạng đang bận"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Thiếu quyền Micro"
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "Không hỗ trợ tiếng Việt"
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "Gói tiếng Việt chưa sẵn sàng"
        else -> "Lỗi nhận dạng (mã $code)"
    }
}
