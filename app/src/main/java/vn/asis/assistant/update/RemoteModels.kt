package vn.asis.assistant.update

data class RemoteConfig(
    val configVersion: Int = 1,
    val updatedAt: String = "",
    val announcement: String = "",
    val recommendedGeminiModel: String = "gemini-3.1-flash-lite",
    val forceRecommendedModel: Boolean = false,
    val fallbackGeminiModels: List<String> = listOf("gemini-3.5-flash-lite", "gemini-4-hydrogen"),
    val extraChildPromptRules: String = "",
    val extraAdultPromptRules: String = "",
    val remoteBlockedPackages: Set<String> = emptySet(),
    val remoteDailyLimitMinOverride: Int = 0
)

data class RemoteVersionInfo(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val releaseNotes: String = "",
    val mandatory: Boolean = false
)

sealed class RemoteSyncResult {
    data class Success(val config: RemoteConfig) : RemoteSyncResult()
    data class Error(val message: String) : RemoteSyncResult()
}

sealed class UpdateCheckResult {
    data class UpdateAvailable(val info: RemoteVersionInfo) : UpdateCheckResult()
    data class UpToDate(val localVersionCode: Long, val localVersionName: String) : UpdateCheckResult()
    data class Error(val message: String) : UpdateCheckResult()
}
