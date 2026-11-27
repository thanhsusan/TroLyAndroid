package vn.asis.core.voice

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import vn.asis.core.common.AsisLog
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

class AndroidTtsProvider(
    context: Context
) : TtsProvider {

    private val appContext = context.applicationContext

    override val id: String = "android"
    override val displayName: String = "Giọng mặc định Android"

    @Volatile
    var speechRate: Float = 1.0f

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var langStatus: Int = TextToSpeech.LANG_MISSING_DATA

    // Keep a strong reference so TTS engines cannot GC the active listener mid-utterance.
    @Volatile
    private var activeUtteranceListener: UtteranceProgressListener? = null

    private val initDeferred = CompletableDeferred<Boolean>()

    init {
        initEngine(preferGoogle = true)
    }

    private fun initEngine(preferGoogle: Boolean) {
        val listener = TextToSpeech.OnInitListener { status ->
            if (status == TextToSpeech.SUCCESS) {
                val instance = tts
                if (instance != null) {
                    val result = instance.setLanguage(Locale("vi", "VN"))
                    langStatus = result
                    instance.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    AsisLog.i("AndroidTTS initialized (preferGoogle=$preferGoogle), vi-VN status=$result")
                    if (!initDeferred.isCompleted) initDeferred.complete(true)
                } else {
                    if (!initDeferred.isCompleted) initDeferred.complete(false)
                }
            } else if (preferGoogle) {
                AsisLog.w("Google TTS init failed (status=$status), falling back to default engine")
                try {
                    tts?.shutdown()
                } catch (_: Throwable) {
                }
                initEngine(preferGoogle = false)
            } else {
                AsisLog.e("Default TTS init failed (status=$status)")
                if (!initDeferred.isCompleted) initDeferred.complete(false)
            }
        }

        tts = try {
            if (preferGoogle) {
                TextToSpeech(appContext, listener, "com.google.android.tts")
            } else {
                TextToSpeech(appContext, listener)
            }
        } catch (t: Throwable) {
            AsisLog.e("Exception creating TextToSpeech (preferGoogle=$preferGoogle)", t)
            if (preferGoogle) {
                initEngine(preferGoogle = false)
                return
            }
            if (!initDeferred.isCompleted) initDeferred.complete(false)
            null
        }
    }

    fun languageStatus(): Int = langStatus

    override suspend fun isAvailable(): Boolean {
        val ready = initDeferred.await()
        return ready && langStatus >= TextToSpeech.LANG_AVAILABLE
    }

    override suspend fun speak(text: String, voice: VoiceOption?): TtsResult {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return TtsResult.Success

        val ready = initDeferred.await()
        val instance = tts
        if (!ready || instance == null) {
            return TtsResult.Failure("TextToSpeech chưa sẵn sàng")
        }

        if (voice != null) {
            instance.voices?.firstOrNull { it.name == voice.id }?.let { instance.voice = it }
        }
        instance.setSpeechRate(speechRate.coerceIn(0.5f, 2.0f))

        val maxLen = TextToSpeech.getMaxSpeechInputLength().coerceIn(400, 3500)
        val chunks = splitText(trimmed, maxLen)
        val finalUtteranceId = UUID.randomUUID().toString()
        val timeoutMs = (trimmed.length * 140L).coerceIn(8_000L, 45_000L)
        val startedSpeaking = AtomicBoolean(false)

        val result = withTimeoutOrNull(timeoutMs) {
            coroutineScope {
                var completionCont: kotlinx.coroutines.CancellableContinuation<TtsResult>? = null

                val watchdogJob = launch {
                    delay(1200L)
                    var idleChecks = 0
                    val requiredIdleChecks = if (chunks.size > 1) 4 else 2
                    val startMs = System.currentTimeMillis()
                    while (true) {
                        val speaking = try {
                            instance.isSpeaking
                        } catch (_: Throwable) {
                            false
                        }
                        if (speaking) {
                            startedSpeaking.set(true)
                            idleChecks = 0
                        } else if (startedSpeaking.get()) {
                            idleChecks++
                            if (idleChecks >= requiredIdleChecks) {
                                AsisLog.w("AndroidTTS watchdog completed speech (missing onDone) for $finalUtteranceId")
                                val c = completionCont
                                if (c != null && c.isActive) {
                                    c.resume(TtsResult.Success)
                                }
                                break
                            }
                        } else if (System.currentTimeMillis() - startMs >= 4_500L) {
                            AsisLog.w("AndroidTTS watchdog never saw playback start for $finalUtteranceId")
                            val c = completionCont
                            if (c != null && c.isActive) {
                                c.resume(TtsResult.Success)
                            }
                            break
                        }
                        delay(250L)
                    }
                }

                try {
                    suspendCancellableCoroutine { cont ->
                        completionCont = cont
                        val listener = object : UtteranceProgressListener() {
                            override fun onStart(utteranceId: String?) {
                                startedSpeaking.set(true)
                            }

                            override fun onDone(utteranceId: String?) {
                                if (utteranceId == finalUtteranceId && cont.isActive) {
                                    cont.resume(TtsResult.Success)
                                }
                            }

                            @Deprecated("Deprecated in Java")
                            override fun onError(utteranceId: String?) {
                                if (cont.isActive) {
                                    cont.resume(TtsResult.Failure("Lỗi phát âm thanh TTS ($utteranceId)"))
                                }
                            }

                            override fun onError(utteranceId: String?, errorCode: Int) {
                                if (cont.isActive) {
                                    cont.resume(TtsResult.Failure("Lỗi phát âm thanh TTS (mã $errorCode)"))
                                }
                            }

                            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                                if (utteranceId == finalUtteranceId && cont.isActive) {
                                    cont.resume(TtsResult.Cancelled)
                                }
                            }
                        }
                        activeUtteranceListener = listener
                        instance.setOnUtteranceProgressListener(listener)

                        cont.invokeOnCancellation {
                            completionCont = null
                            try {
                                instance.stop()
                            } catch (_: Throwable) {
                            }
                        }

                        chunks.forEachIndexed { index, chunk ->
                            val queueMode = if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                            val uid = if (index == chunks.lastIndex) finalUtteranceId else "${finalUtteranceId}_$index"
                            val code = instance.speak(chunk, queueMode, null, uid)
                            if (code == TextToSpeech.ERROR) {
                                if (cont.isActive) {
                                    cont.resume(TtsResult.Failure("TextToSpeech.speak trả về ERROR"))
                                }
                                return@suspendCancellableCoroutine
                            }
                        }
                    }
                } finally {
                    watchdogJob.cancel()
                    completionCont = null
                }
            }
        }

        if (result == null) {
            AsisLog.w("AndroidTTS speak timed out after ${timeoutMs}ms, stopping engine")
            stop()
            return TtsResult.Success
        }
        return result
    }

    override fun stop() {
        try {
            tts?.stop()
        } catch (_: Throwable) {
        }
    }

    override fun voices(): List<VoiceOption> {
        val instance = tts ?: return emptyList()
        return try {
            instance.voices
                ?.filter { it.locale?.language == "vi" }
                ?.map {
                    VoiceOption(
                        id = it.name,
                        displayName = "${it.name} (${it.locale.toLanguageTag()})",
                        locale = it.locale.toLanguageTag()
                    )
                }
                .orEmpty()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun shutdown() {
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Throwable) {
        }
    }

    private fun splitText(text: String, maxLen: Int): List<String> {
        if (text.length <= maxLen) return listOf(text)
        val result = mutableListOf<String>()
        var start = 0
        while (start < text.length) {
            val endLimit = (start + maxLen).coerceAtMost(text.length)
            if (endLimit == text.length) {
                result += text.substring(start).trim()
                break
            }
            var splitAt = text.lastIndexOf('.', endLimit - 1)
            if (splitAt <= start) splitAt = text.lastIndexOf(' ', endLimit - 1)
            if (splitAt <= start) splitAt = endLimit
            val piece = text.substring(start, splitAt).trim()
            if (piece.isNotEmpty()) result += piece
            start = if (splitAt < text.length && (text[splitAt] == ' ' || text[splitAt] == '.')) splitAt + 1 else splitAt
        }
        return result.ifEmpty { listOf(text) }
    }
}
