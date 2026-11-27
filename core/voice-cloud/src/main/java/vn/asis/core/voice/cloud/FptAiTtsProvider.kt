package vn.asis.core.voice.cloud

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import vn.asis.core.common.AsisLog
import vn.asis.core.voice.TtsProvider
import vn.asis.core.voice.TtsResult
import vn.asis.core.voice.VoiceOption
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.abs

class FptAiTtsProvider(
    context: Context,
    private val client: OkHttpClient,
    private val apiKeyProvider: suspend () -> String?,
    private val defaultVoiceProvider: suspend () -> String? = { DEFAULT_VOICE },
    private val speechRateProvider: suspend () -> Float = { 1.0f }
) : TtsProvider {

    private val cacheDir = File(context.applicationContext.cacheDir, "tts_cache").apply { mkdirs() }
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var activePlayer: MediaPlayer? = null

    override val id: String = PROVIDER_ID
    override val displayName: String = "FPT.AI (Giọng miền Nam)"

    override suspend fun isAvailable(): Boolean {
        return !apiKeyProvider().isNullOrBlank()
    }

    override fun voices(): List<VoiceOption> = SUPPORTED_VOICES

    override suspend fun speak(text: String, voice: VoiceOption?): TtsResult {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return TtsResult.Success
        if (trimmed.length < 3) {
            return TtsResult.Failure("Văn bản quá ngắn cho FPT.AI (< 3 ký tự)")
        }

        val apiKey = apiKeyProvider()?.trim().orEmpty()
        if (apiKey.isEmpty()) {
            return TtsResult.Failure("Chưa nhập FPT.AI API Key")
        }

        val voiceId = voice?.id?.takeIf { id -> SUPPORTED_VOICES.any { it.id == id } }
            ?: defaultVoiceProvider()?.takeIf { id -> SUPPORTED_VOICES.any { it.id == id } }
            ?: DEFAULT_VOICE

        val rate = speechRateProvider().coerceIn(0.6f, 1.8f)
        val fptSpeed = toFptSpeed(rate)
        val cachedFile = cacheFileFor(voiceId, fptSpeed, trimmed)

        val audioFile = if (cachedFile.exists() && cachedFile.length() > 256L) {
            AsisLog.d("FPT.AI TTS cache hit: ${cachedFile.name}")
            cachedFile.setLastModified(System.currentTimeMillis())
            cachedFile
        } else {
            val synthesized = synthesizeAndDownload(apiKey, voiceId, fptSpeed, trimmed, cachedFile)
            if (synthesized == null) {
                return TtsResult.Failure("Không thể tạo hoặc tải âm thanh từ FPT.AI")
            }
            trimCacheIfNeeded()
            synthesized
        }

        return playFile(audioFile)
    }

    override fun stop() {
        val player = activePlayer ?: return
        activePlayer = null
        try {
            if (player.isPlaying) player.stop()
        } catch (_: Throwable) {
        }
        try {
            player.release()
        } catch (_: Throwable) {
        }
    }

    private suspend fun synthesizeAndDownload(
        apiKey: String,
        voiceId: String,
        fptSpeed: String,
        text: String,
        targetFile: File
    ): File? = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(ENDPOINT_URL)
            .addHeader("api-key", apiKey)
            .addHeader("api_key", apiKey)
            .addHeader("voice", voiceId)
            .addHeader("speed", fptSpeed)
            .post(text.toRequestBody("text/plain; charset=utf-8".toMediaType()))
            .build()

        val asyncUrl = try {
            client.newCall(request).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    AsisLog.w("FPT.AI HTTP ${resp.code}: ${raw.take(200)}")
                    return@withContext null
                }
                val parsed = runCatching { json.decodeFromString<FptResponse>(raw) }.getOrNull()
                if (parsed == null || parsed.error != 0 || parsed.async.isNullOrBlank()) {
                    AsisLog.w("FPT.AI API error=${parsed?.error} msg=${parsed?.message ?: raw.take(160)}")
                    return@withContext null
                }
                parsed.async
            }
        } catch (t: Throwable) {
            AsisLog.w("FPT.AI synthesis request failed", t)
            return@withContext null
        }

        for (attempt in 1..12) {
            delay(if (attempt == 1) 250L else 280L)
            try {
                val dlReq = Request.Builder().url(asyncUrl).get().build()
                client.newCall(dlReq).execute().use { dlResp ->
                    if (dlResp.isSuccessful) {
                        val bytes = dlResp.body?.bytes()
                        if (bytes != null && bytes.size > 256 && !looksLikeTextError(bytes)) {
                            val tmpFile = File(cacheDir, "${targetFile.name}.tmp")
                            tmpFile.writeBytes(bytes)
                            if (targetFile.exists()) targetFile.delete()
                            tmpFile.renameTo(targetFile)
                            AsisLog.i("FPT.AI MP3 ready on attempt $attempt (${bytes.size} bytes, voice=$voiceId)")
                            return@withContext targetFile
                        }
                    }
                }
            } catch (t: Throwable) {
                AsisLog.d("FPT.AI poll attempt $attempt error: ${t.message}")
            }
        }

        AsisLog.w("FPT.AI timed out waiting for MP3 after 12 attempts")
        null
    }

    private suspend fun playFile(file: File): TtsResult {
        val result = withTimeoutOrNull(45_000L) {
            coroutineScope {
                stop()
                val player = MediaPlayer()
                activePlayer = player
                val started = AtomicBoolean(false)
                val released = AtomicBoolean(false)
                var completionCont: kotlinx.coroutines.CancellableContinuation<TtsResult>? = null

                fun cleanup() {
                    if (activePlayer === player) {
                        activePlayer = null
                    }
                    if (released.compareAndSet(false, true)) {
                        try {
                            player.release()
                        } catch (_: Throwable) {
                        }
                    }
                }

                val watchdogJob = launch {
                    delay(1200L)
                    val startMs = System.currentTimeMillis()
                    while (!released.get()) {
                        val playing = try {
                            player.isPlaying
                        } catch (_: Throwable) {
                            false
                        }
                        if (playing) {
                            started.set(true)
                        } else if (started.get()) {
                            delay(350L)
                            val stillPlaying = try {
                                !released.get() && player.isPlaying
                            } catch (_: Throwable) {
                                false
                            }
                            if (!stillPlaying) {
                                AsisLog.w("FPT.AI MediaPlayer watchdog completed playback (missing onCompletion)")
                                cleanup()
                                val c = completionCont
                                if (c != null && c.isActive) {
                                    c.resume(TtsResult.Success)
                                }
                                break
                            }
                        } else if (System.currentTimeMillis() - startMs >= 6_000L) {
                            AsisLog.w("FPT.AI MediaPlayer watchdog timed out waiting for prepare")
                            cleanup()
                            val c = completionCont
                            if (c != null && c.isActive) {
                                c.resume(TtsResult.Failure("Hết thời gian chuẩn bị phát âm thanh"))
                            }
                            break
                        }
                        delay(250L)
                    }
                }

                try {
                    suspendCancellableCoroutine { cont ->
                        completionCont = cont
                        try {
                            player.setAudioAttributes(
                                AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                    .build()
                            )
                            player.setDataSource(file.absolutePath)
                            player.setOnCompletionListener {
                                cleanup()
                                if (cont.isActive) cont.resume(TtsResult.Success)
                            }
                            player.setOnErrorListener { _, what, extra ->
                                AsisLog.w("MediaPlayer error what=$what extra=$extra")
                                cleanup()
                                if (cont.isActive) cont.resume(TtsResult.Failure("Lỗi phát file âm thanh ($what/$extra)"))
                                true
                            }
                            player.setOnPreparedListener { mp ->
                                if (cont.isActive) {
                                    started.set(true)
                                    mp.start()
                                } else {
                                    cleanup()
                                }
                            }
                            cont.invokeOnCancellation {
                                completionCont = null
                                cleanup()
                            }
                            player.prepareAsync()
                        } catch (t: Throwable) {
                            AsisLog.e("FPT.AI MediaPlayer setup failed", t)
                            cleanup()
                            if (cont.isActive) {
                                cont.resume(TtsResult.Failure("Không phát được âm thanh: ${t.message}", t))
                            }
                        }
                    }
                } finally {
                    watchdogJob.cancel()
                    completionCont = null
                    cleanup()
                }
            }
        }
        if (result == null) {
            AsisLog.w("FPT.AI MediaPlayer timed out after 45s")
            stop()
            return TtsResult.Success
        }
        return result
    }

    private fun looksLikeTextError(bytes: ByteArray): Boolean {
        val head = String(bytes, 0, minOf(bytes.size, 32), Charsets.UTF_8).trimStart()
        return head.startsWith("<") || head.startsWith("{")
    }

    private fun toFptSpeed(speechRate: Float): String {
        val mapped = ((speechRate - 1.0f) * 3f).coerceIn(-2f, 2f)
        return if (abs(mapped) < 0.1f) "0" else String.format(Locale.US, "%.1f", mapped)
    }

    private fun cacheFileFor(voiceId: String, speed: String, text: String): File {
        val key = "$PROVIDER_ID|$voiceId|$speed|$text"
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }
        return File(cacheDir, "$hex.mp3")
    }

    private fun trimCacheIfNeeded() {
        val files = cacheDir.listFiles { f -> f.isFile && f.name.endsWith(".mp3") } ?: return
        if (files.size <= MAX_CACHE_FILES) return
        files.sortedBy { it.lastModified() }
            .take(files.size - MAX_CACHE_FILES)
            .forEach { it.delete() }
    }

    @Serializable
    private data class FptResponse(
        val error: Int = -1,
        val async: String? = null,
        val message: String? = null
    )

    companion object {
        const val PROVIDER_ID = "fpt_ai"
        const val DEFAULT_VOICE = "lannhi"
        private const val ENDPOINT_URL = "https://api.fpt.ai/hmi/tts/v5"
        private const val MAX_CACHE_FILES = 80

        val SUPPORTED_VOICES = listOf(
            VoiceOption("lannhi", "Lan Nhi — Nữ miền Nam", "vi-VN", "Nữ"),
            VoiceOption("linhsan", "Linh San — Nữ miền Nam", "vi-VN", "Nữ"),
            VoiceOption("minhquang", "Minh Quang — Nam miền Nam", "vi-VN", "Nam"),
            VoiceOption("banmai", "Ban Mai — Nữ miền Bắc", "vi-VN", "Nữ"),
            VoiceOption("thuminh", "Thu Minh — Nữ miền Bắc", "vi-VN", "Nữ"),
            VoiceOption("giahuy", "Gia Huy — Nam miền Trung", "vi-VN", "Nam")
        )
    }
}
