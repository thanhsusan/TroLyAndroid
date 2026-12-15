package vn.asis.assistant.update

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import vn.asis.core.common.AsisLog
import vn.asis.core.data.SettingsRepository

class RemoteConfigManager(
    private val client: OkHttpClient,
    private val settings: SettingsRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _config = MutableStateFlow(RemoteConfig())
    val config: StateFlow<RemoteConfig> = _config.asStateFlow()

    init {
        scope.launch {
            val cached = settings.cachedRemoteConfigJson.first()
            if (cached.isNotBlank()) {
                runCatching { parseConfigJson(cached) }
                    .onSuccess { _config.value = it }
            }
        }
    }

    suspend fun syncNow(): RemoteSyncResult = withContext(Dispatchers.IO) {
        val url = settings.remoteConfigUrl.first().trim()
        if (url.isEmpty()) {
            return@withContext RemoteSyncResult.Error("Chưa cấu hình URL config.json")
        }

        val rawJson = fetchTextNoCache(client, url)
            ?: return@withContext RemoteSyncResult.Error("Không tải được config.json từ GitHub")

        val parsed = try {
            parseConfigJson(rawJson)
        } catch (t: Throwable) {
            AsisLog.w("RemoteConfigManager parse failed", t)
            return@withContext RemoteSyncResult.Error("File config.json không hợp lệ: ${t.message}")
        }

        settings.setCachedRemoteConfigJson(rawJson, System.currentTimeMillis())
        _config.value = parsed
        AsisLog.i(
            "RemoteConfig synced v${parsed.configVersion} updatedAt=${parsed.updatedAt} " +
                "forceModel=${parsed.forceRecommendedModel} blocked=${parsed.remoteBlockedPackages.size}"
        )
        RemoteSyncResult.Success(parsed)
    }

    companion object {
        fun parseConfigJson(jsonText: String): RemoteConfig {
            val obj = JSONObject(jsonText)
            val fallbacks = buildList {
                obj.optJSONArray("fallbackGeminiModels")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val s = arr.optString(i).trim()
                        if (s.isNotEmpty()) add(s)
                    }
                }
            }.ifEmpty { listOf("gemini-3.5-flash-lite", "gemini-4-hydrogen") }

            val blocked = buildSet {
                obj.optJSONArray("remoteBlockedPackages")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val pkg = arr.optString(i).trim()
                        if (pkg.isNotEmpty()) add(pkg)
                    }
                }
            }

            return RemoteConfig(
                configVersion = obj.optInt("configVersion", 1),
                updatedAt = obj.optString("updatedAt", "").trim(),
                announcement = obj.optString("announcement", "").trim(),
                recommendedGeminiModel = obj.optString("recommendedGeminiModel", "gemini-3.1-flash-lite")
                    .trim()
                    .ifEmpty { "gemini-3.1-flash-lite" },
                forceRecommendedModel = obj.optBoolean("forceRecommendedModel", false),
                fallbackGeminiModels = fallbacks,
                extraChildPromptRules = obj.optString("extraChildPromptRules", "").trim(),
                extraAdultPromptRules = obj.optString("extraAdultPromptRules", "").trim(),
                remoteBlockedPackages = blocked,
                remoteDailyLimitMinOverride = obj.optInt("remoteDailyLimitMinOverride", 0).coerceAtLeast(0)
            )
        }

        internal fun fetchTextNoCache(client: OkHttpClient, baseUrl: String): String? {
            val sep = if (baseUrl.contains("?")) "&" else "?"
            val bustedUrl = "${baseUrl}${sep}t=${System.currentTimeMillis()}"
            val req = Request.Builder()
                .url(bustedUrl)
                .header("Cache-Control", "no-cache")
                .header("User-Agent", "TroLyAndroid-ASIS/1.0")
                .get()
                .build()
            return try {
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        AsisLog.w("HTTP ${resp.code} fetching $baseUrl")
                        null
                    } else {
                        resp.body?.string()
                    }
                }
            } catch (t: Throwable) {
                AsisLog.w("Network error fetching $baseUrl: ${t.message}")
                null
            }
        }
    }
}
