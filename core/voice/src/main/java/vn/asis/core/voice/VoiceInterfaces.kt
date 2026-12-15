package vn.asis.core.voice

import kotlinx.coroutines.flow.Flow
import java.util.Locale

sealed interface SttEvent {
    data object Ready : SttEvent
    data class Partial(val text: String) : SttEvent
    data class Final(val text: String) : SttEvent
    data class RmsChanged(val rmsDb: Float) : SttEvent
    data class Error(val code: Int, val message: String) : SttEvent
}

interface SttProvider {
    val id: String
    fun listen(locale: Locale = Locale("vi", "VN"), preferOffline: Boolean = false): Flow<SttEvent>
    fun stop()
}

data class VoiceOption(
    val id: String,
    val displayName: String,
    val locale: String = "vi-VN",
    val gender: String? = null
)

sealed interface TtsResult {
    data object Success : TtsResult
    data object Cancelled : TtsResult
    data class Failure(val reason: String, val cause: Throwable? = null) : TtsResult
}

interface TtsProvider {
    val id: String
    val displayName: String
    suspend fun isAvailable(): Boolean
    suspend fun speak(text: String, voice: VoiceOption? = null): TtsResult
    fun stop()
    fun voices(): List<VoiceOption>
}
