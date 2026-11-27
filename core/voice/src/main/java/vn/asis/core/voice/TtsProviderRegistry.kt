package vn.asis.core.voice

import vn.asis.core.common.AsisLog

class TtsProviderRegistry(
    private val providers: List<TtsProvider>,
    private val selectedId: suspend () -> String,
    private val selectedVoiceId: suspend () -> String? = { null },
    private val fallbackId: String = "android"
) {
    suspend fun speak(text: String, voice: VoiceOption? = null): TtsResult {
        return speakWithInfo(text, voice).second
    }

    suspend fun speakWithInfo(text: String, voice: VoiceOption? = null): Pair<String, TtsResult> {
        val wantedId = selectedId()
        val chosen = providers.firstOrNull { it.id == wantedId }
        if (chosen != null && chosen.isAvailable()) {
            val resolvedVoice = voice ?: selectedVoiceId()?.let { vId ->
                chosen.voices().firstOrNull { it.id == vId }
            }
            val result = chosen.speak(text, resolvedVoice)
            AsisLog.d("TTS[${chosen.id}] finished result=$result")
            if (result !is TtsResult.Failure) return chosen.id to result
            AsisLog.w("TTS provider '${chosen.id}' failed (${result.reason}), checking fallback")
        }
        val fallback = providers.firstOrNull { it.id == fallbackId }
        if (fallback != null && fallback.id != chosen?.id && fallback.isAvailable()) {
            val fbRes = fallback.speak(text, null)
            AsisLog.d("TTS fallback[${fallback.id}] finished result=$fbRes")
            return fallback.id to fbRes
        }
        return fallbackId to TtsResult.Failure("Không có bộ đọc TTS khả dụng")
    }

    fun stop() {
        providers.forEach {
            try {
                it.stop()
            } catch (_: Throwable) {
            }
        }
    }

    fun all(): List<TtsProvider> = providers
}
