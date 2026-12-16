package vn.asis.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import vn.asis.core.common.AppMode
import vn.asis.core.common.MemberProfile
import java.time.LocalDate

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "asis_settings")

class SettingsRepository(context: Context) {

    private val store = context.applicationContext.settingsDataStore

    val geminiModel: Flow<String> = store.data.map {
        val saved = it[KEY_GEMINI_MODEL]?.trim()
        if (saved.isNullOrEmpty() || saved in LEGACY_GEMINI_MODELS) DEFAULT_GEMINI_MODEL else saved
    }
    val ttsProvider: Flow<String> = store.data.map { it[KEY_TTS_PROVIDER] ?: DEFAULT_TTS_PROVIDER }
    val ttsVoice: Flow<String?> = store.data.map { it[KEY_TTS_VOICE] ?: DEFAULT_TTS_VOICE }
    val speechRate: Flow<Float> = store.data.map { it[KEY_SPEECH_RATE] ?: 1.0f }
    val testMode: Flow<AppMode> = store.data.map {
        runCatching { AppMode.valueOf(it[KEY_TEST_MODE] ?: AppMode.ADULT.name) }.getOrDefault(AppMode.ADULT)
    }
    val userHonorific: Flow<String> = store.data.map { it[KEY_USER_HONORIFIC] ?: "bạn" }
    val assistantPronoun: Flow<String> = store.data.map { it[KEY_ASSISTANT_PRONOUN] ?: "mình" }
    val bubbleX: Flow<Int> = store.data.map { it[KEY_BUBBLE_X] ?: -1 }
    val bubbleY: Flow<Int> = store.data.map { it[KEY_BUBBLE_Y] ?: -1 }
    val assistantEnabled: Flow<Boolean> = store.data.map { it[KEY_ASSISTANT_ENABLED] ?: false }

    val dailyLimitMinutes: Flow<Int> = store.data.map { it[KEY_DAILY_LIMIT_MIN] ?: DEFAULT_DAILY_LIMIT_MIN }
    val blinkReminderMinutes: Flow<Int> = store.data.map { it[KEY_BLINK_REMINDER_MIN] ?: DEFAULT_BLINK_REMINDER_MIN }
    val breakDurationMinutes: Flow<Int> = store.data.map { it[KEY_BREAK_DURATION_MIN] ?: DEFAULT_BREAK_DURATION_MIN }
    val faceRecognitionEnabled: Flow<Boolean> = store.data.map { it[KEY_FACE_RECOGNITION_ENABLED] ?: true }
    val collectUnknownFaces: Flow<Boolean> = store.data.map { it[KEY_COLLECT_UNKNOWN_FACES] ?: true }
    val faceScanIntervalMin: Flow<Int> = store.data.map { it[KEY_FACE_SCAN_INTERVAL_MIN] ?: DEFAULT_FACE_SCAN_INTERVAL_MIN }
    val remoteReportEnabled: Flow<Boolean> = store.data.map { it[KEY_REMOTE_REPORT_ENABLED] ?: false }
    val ntfyTopic: Flow<String> = store.data.map { it[KEY_NTFY_TOPIC] ?: "" }
    val telegramChatId: Flow<String> = store.data.map { it[KEY_TELEGRAM_CHAT_ID] ?: "" }
    val telegramLastUpdateId: Flow<Long> = store.data.map { it[KEY_TELEGRAM_LAST_UPDATE_ID] ?: 0L }
    val telegramWelcomeVersion: Flow<Int> = store.data.map { it[KEY_TELEGRAM_WELCOME_VERSION] ?: 0 }
    val remoteReportIntervalMin: Flow<Int> = store.data.map { it[KEY_REMOTE_REPORT_INTERVAL_MIN] ?: DEFAULT_REMOTE_REPORT_INTERVAL_MIN }
    val instantAppBlockEnabled: Flow<Boolean> = store.data.map { it[KEY_INSTANT_APP_BLOCK_ENABLED] ?: true }
    val strictChildFallbackEnabled: Flow<Boolean> = store.data.map { it[KEY_STRICT_CHILD_FALLBACK] ?: true }
    val blockSystemSettingsInChildMode: Flow<Boolean> = store.data.map { it[KEY_BLOCK_SYSTEM_SETTINGS] ?: false }
    val remoteConfigUrl: Flow<String> = store.data.map {
        it[KEY_REMOTE_CONFIG_URL]?.takeIf { url -> url.isNotBlank() } ?: DEFAULT_REMOTE_CONFIG_URL
    }
    val remoteVersionUrl: Flow<String> = store.data.map {
        it[KEY_REMOTE_VERSION_URL]?.takeIf { url -> url.isNotBlank() } ?: DEFAULT_REMOTE_VERSION_URL
    }
    val cachedRemoteConfigJson: Flow<String> = store.data.map { it[KEY_CACHED_REMOTE_CONFIG_JSON] ?: "" }
    val cachedRemoteVersionJson: Flow<String> = store.data.map { it[KEY_CACHED_REMOTE_VERSION_JSON] ?: "" }
    val lastRemoteConfigSyncMs: Flow<Long> = store.data.map { it[KEY_LAST_REMOTE_CONFIG_SYNC_MS] ?: 0L }
    val lastUpdateCheckMs: Flow<Long> = store.data.map { it[KEY_LAST_UPDATE_CHECK_MS] ?: 0L }
    val usedSecondsToday: Flow<Int> = store.data.map { prefs ->
        val today = LocalDate.now().toEpochDay()
        if (prefs[KEY_USED_EPOCH_DAY] == today) prefs[KEY_USED_SECONDS_TODAY] ?: 0 else 0
    }

    suspend fun setGeminiModel(model: String) {
        val cleaned = model.trim().ifEmpty { DEFAULT_GEMINI_MODEL }
        store.edit { it[KEY_GEMINI_MODEL] = cleaned }
    }

    suspend fun setTtsProvider(providerId: String) {
        store.edit { it[KEY_TTS_PROVIDER] = providerId }
    }

    suspend fun setTtsVoice(voiceId: String?) {
        store.edit { prefs ->
            if (voiceId.isNullOrBlank()) prefs.remove(KEY_TTS_VOICE) else prefs[KEY_TTS_VOICE] = voiceId
        }
    }

    suspend fun setSpeechRate(rate: Float) {
        store.edit { it[KEY_SPEECH_RATE] = rate.coerceIn(0.6f, 1.8f) }
    }

    suspend fun setTestMode(mode: AppMode) {
        store.edit { it[KEY_TEST_MODE] = mode.name }
    }

    suspend fun setUserHonorific(honorific: String) {
        val cleaned = honorific.trim().ifEmpty { "bạn" }
        store.edit { it[KEY_USER_HONORIFIC] = cleaned }
    }

    suspend fun setAssistantPronoun(pronoun: String) {
        val cleaned = pronoun.trim().ifEmpty { "mình" }
        store.edit { it[KEY_ASSISTANT_PRONOUN] = cleaned }
    }

    suspend fun setBubblePosition(x: Int, y: Int) {
        store.edit {
            it[KEY_BUBBLE_X] = x
            it[KEY_BUBBLE_Y] = y
        }
    }

    suspend fun setAssistantEnabled(enabled: Boolean) {
        store.edit { it[KEY_ASSISTANT_ENABLED] = enabled }
    }

    suspend fun setDailyLimitMinutes(minutes: Int) {
        store.edit { it[KEY_DAILY_LIMIT_MIN] = minutes.coerceIn(1, 360) }
    }

    suspend fun setBlinkReminderMinutes(minutes: Int) {
        store.edit { it[KEY_BLINK_REMINDER_MIN] = minutes.coerceIn(1, 120) }
    }

    suspend fun setBreakDurationMinutes(minutes: Int) {
        store.edit { it[KEY_BREAK_DURATION_MIN] = minutes.coerceIn(1, 60) }
    }

    suspend fun setFaceRecognitionEnabled(enabled: Boolean) {
        store.edit { it[KEY_FACE_RECOGNITION_ENABLED] = enabled }
    }

    suspend fun setFaceScanIntervalMin(minutes: Int) {
        store.edit { it[KEY_FACE_SCAN_INTERVAL_MIN] = minutes.coerceIn(1, 60) }
    }

    suspend fun setCollectUnknownFaces(enabled: Boolean) {
        store.edit { it[KEY_COLLECT_UNKNOWN_FACES] = enabled }
    }

    suspend fun setRemoteReportEnabled(enabled: Boolean) {
        store.edit { it[KEY_REMOTE_REPORT_ENABLED] = enabled }
    }

    suspend fun setNtfyTopic(topic: String) {
        store.edit { it[KEY_NTFY_TOPIC] = topic.trim() }
    }

    suspend fun setTelegramChatId(chatId: String) {
        store.edit { it[KEY_TELEGRAM_CHAT_ID] = chatId.trim() }
    }

    suspend fun setTelegramLastUpdateId(updateId: Long) {
        store.edit { it[KEY_TELEGRAM_LAST_UPDATE_ID] = updateId }
    }

    suspend fun setTelegramWelcomeVersion(version: Int) {
        store.edit { it[KEY_TELEGRAM_WELCOME_VERSION] = version }
    }

    suspend fun setRemoteReportIntervalMin(minutes: Int) {
        store.edit { it[KEY_REMOTE_REPORT_INTERVAL_MIN] = minutes.coerceIn(5, 240) }
    }

    suspend fun setInstantAppBlockEnabled(enabled: Boolean) {
        store.edit { it[KEY_INSTANT_APP_BLOCK_ENABLED] = enabled }
    }

    suspend fun setStrictChildFallbackEnabled(enabled: Boolean) {
        store.edit { it[KEY_STRICT_CHILD_FALLBACK] = enabled }
    }

    suspend fun setBlockSystemSettingsInChildMode(enabled: Boolean) {
        store.edit { it[KEY_BLOCK_SYSTEM_SETTINGS] = enabled }
    }

    suspend fun setRemoteConfigUrl(url: String) {
        val cleaned = url.trim().ifEmpty { DEFAULT_REMOTE_CONFIG_URL }
        store.edit { it[KEY_REMOTE_CONFIG_URL] = cleaned }
    }

    suspend fun setRemoteVersionUrl(url: String) {
        val cleaned = url.trim().ifEmpty { DEFAULT_REMOTE_VERSION_URL }
        store.edit { it[KEY_REMOTE_VERSION_URL] = cleaned }
    }

    suspend fun setCachedRemoteConfigJson(jsonText: String, syncMs: Long) {
        store.edit {
            it[KEY_CACHED_REMOTE_CONFIG_JSON] = jsonText
            it[KEY_LAST_REMOTE_CONFIG_SYNC_MS] = syncMs
        }
    }

    suspend fun setCachedRemoteVersionJson(jsonText: String, checkMs: Long) {
        store.edit {
            it[KEY_CACHED_REMOTE_VERSION_JSON] = jsonText
            it[KEY_LAST_UPDATE_CHECK_MS] = checkMs
        }
    }

    suspend fun setLastUpdateCheckMs(checkMs: Long) {
        store.edit { it[KEY_LAST_UPDATE_CHECK_MS] = checkMs }
    }

    suspend fun resetRemoteUrlsToDefault() {
        store.edit {
            it[KEY_REMOTE_CONFIG_URL] = DEFAULT_REMOTE_CONFIG_URL
            it[KEY_REMOTE_VERSION_URL] = DEFAULT_REMOTE_VERSION_URL
        }
    }

    suspend fun getUsedSecondsToday(): Int {
        val prefs = store.data.first()
        val today = LocalDate.now().toEpochDay()
        return if (prefs[KEY_USED_EPOCH_DAY] == today) prefs[KEY_USED_SECONDS_TODAY] ?: 0 else 0
    }

    suspend fun addUsedSecondsToday(deltaSec: Int): Int {
        if (deltaSec <= 0) return getUsedSecondsToday()
        val today = LocalDate.now().toEpochDay()
        var newTotal = 0
        store.edit { prefs ->
            val current = if (prefs[KEY_USED_EPOCH_DAY] == today) prefs[KEY_USED_SECONDS_TODAY] ?: 0 else 0
            newTotal = current + deltaSec
            prefs[KEY_USED_EPOCH_DAY] = today
            prefs[KEY_USED_SECONDS_TODAY] = newTotal
        }
        return newTotal
    }

    suspend fun grantExtraMinutesToday(extraMin: Int) {
        val today = LocalDate.now().toEpochDay()
        store.edit { prefs ->
            val current = if (prefs[KEY_USED_EPOCH_DAY] == today) prefs[KEY_USED_SECONDS_TODAY] ?: 0 else 0
            val reduced = (current - extraMin * 60).coerceAtLeast(0)
            prefs[KEY_USED_EPOCH_DAY] = today
            prefs[KEY_USED_SECONDS_TODAY] = reduced
        }
    }

    suspend fun resetUsedSecondsToday() {
        val today = LocalDate.now().toEpochDay()
        store.edit { prefs ->
            prefs[KEY_USED_EPOCH_DAY] = today
            prefs[KEY_USED_SECONDS_TODAY] = 0
        }
    }

    suspend fun migrateDefaultTtsOfflineOnce(hasFptApiKey: Boolean = false) {
        store.edit { prefs ->
            if (prefs[KEY_TTS_DEFAULT_MIGRATED_V2] != true) {
                val current = prefs[KEY_TTS_PROVIDER]
                val keepFpt = current == "fpt_ai" && hasFptApiKey
                if (!keepFpt) {
                    prefs[KEY_TTS_PROVIDER] = DEFAULT_TTS_PROVIDER
                }
                prefs[KEY_TTS_DEFAULT_MIGRATED_V2] = true
            }
        }
    }

    suspend fun currentProfile(): MemberProfile {
        val prefs = store.data.first()
        val mode = runCatching { AppMode.valueOf(prefs[KEY_TEST_MODE] ?: AppMode.ADULT.name) }
            .getOrDefault(AppMode.ADULT)
        val honorific = prefs[KEY_USER_HONORIFIC]?.ifBlank { "bạn" } ?: "bạn"
        val pronoun = prefs[KEY_ASSISTANT_PRONOUN]?.ifBlank { "mình" } ?: "mình"
        return MemberProfile(
            id = 0L,
            name = honorific,
            honorific = honorific,
            assistantSelfPronoun = pronoun,
            mode = mode
        )
    }

    companion object {
        const val DEFAULT_GEMINI_MODEL = "gemini-3.1-flash-lite"
        private val LEGACY_GEMINI_MODELS = setOf(
            "gemini-2.5-flash",
            "gemini-2.5-flash-lite",
            "gemini-2.0-flash",
            "gemini-2.0-flash-lite",
            "gemini-3.8-flash-lite"
        )
        const val DEFAULT_TTS_PROVIDER = "android"
        const val DEFAULT_TTS_VOICE = "lannhi"

        const val DEFAULT_DAILY_LIMIT_MIN = 60
        const val DEFAULT_BLINK_REMINDER_MIN = 20
        const val DEFAULT_BREAK_DURATION_MIN = 5
        const val DEFAULT_FACE_SCAN_INTERVAL_MIN = 5
        const val DEFAULT_REMOTE_REPORT_INTERVAL_MIN = 30
        const val DEFAULT_REMOTE_CONFIG_URL =
            "https://raw.githubusercontent.com/thanhsusan/TroLyAndroid/main/remote/config.json"
        const val DEFAULT_REMOTE_VERSION_URL =
            "https://raw.githubusercontent.com/thanhsusan/TroLyAndroid/main/remote/version.json"

        private val KEY_GEMINI_MODEL = stringPreferencesKey("gemini_model")
        private val KEY_TTS_PROVIDER = stringPreferencesKey("tts_provider")
        private val KEY_TTS_DEFAULT_MIGRATED_V2 = booleanPreferencesKey("tts_default_migrated_v2")
        private val KEY_TTS_VOICE = stringPreferencesKey("tts_voice")
        private val KEY_SPEECH_RATE = floatPreferencesKey("speech_rate")
        private val KEY_TEST_MODE = stringPreferencesKey("test_mode")
        private val KEY_USER_HONORIFIC = stringPreferencesKey("user_honorific")
        private val KEY_ASSISTANT_PRONOUN = stringPreferencesKey("assistant_pronoun")
        private val KEY_BUBBLE_X = intPreferencesKey("bubble_x")
        private val KEY_BUBBLE_Y = intPreferencesKey("bubble_y")
        private val KEY_ASSISTANT_ENABLED = booleanPreferencesKey("assistant_enabled")

        private val KEY_DAILY_LIMIT_MIN = intPreferencesKey("daily_limit_min")
        private val KEY_BLINK_REMINDER_MIN = intPreferencesKey("blink_reminder_min")
        private val KEY_BREAK_DURATION_MIN = intPreferencesKey("break_duration_min")
        private val KEY_FACE_RECOGNITION_ENABLED = booleanPreferencesKey("face_recognition_enabled")
        private val KEY_COLLECT_UNKNOWN_FACES = booleanPreferencesKey("collect_unknown_faces")
        private val KEY_FACE_SCAN_INTERVAL_MIN = intPreferencesKey("face_scan_interval_min")
        private val KEY_REMOTE_REPORT_ENABLED = booleanPreferencesKey("remote_report_enabled")
        private val KEY_NTFY_TOPIC = stringPreferencesKey("ntfy_topic")
        private val KEY_TELEGRAM_CHAT_ID = stringPreferencesKey("telegram_chat_id")
        private val KEY_TELEGRAM_LAST_UPDATE_ID = longPreferencesKey("telegram_last_update_id")
        private val KEY_TELEGRAM_WELCOME_VERSION = intPreferencesKey("telegram_welcome_version")
        private val KEY_REMOTE_REPORT_INTERVAL_MIN = intPreferencesKey("remote_report_interval_min")
        private val KEY_INSTANT_APP_BLOCK_ENABLED = booleanPreferencesKey("instant_app_block_enabled")
        private val KEY_STRICT_CHILD_FALLBACK = booleanPreferencesKey("strict_child_fallback")
        private val KEY_BLOCK_SYSTEM_SETTINGS = booleanPreferencesKey("block_system_settings_child")
        private val KEY_USED_SECONDS_TODAY = intPreferencesKey("used_seconds_today")
        private val KEY_USED_EPOCH_DAY = longPreferencesKey("used_epoch_day")
        private val KEY_REMOTE_CONFIG_URL = stringPreferencesKey("remote_config_url")
        private val KEY_REMOTE_VERSION_URL = stringPreferencesKey("remote_version_url")
        private val KEY_CACHED_REMOTE_CONFIG_JSON = stringPreferencesKey("cached_remote_config_json")
        private val KEY_CACHED_REMOTE_VERSION_JSON = stringPreferencesKey("cached_remote_version_json")
        private val KEY_LAST_REMOTE_CONFIG_SYNC_MS = longPreferencesKey("last_remote_config_sync_ms")
        private val KEY_LAST_UPDATE_CHECK_MS = longPreferencesKey("last_update_check_ms")
    }
}
