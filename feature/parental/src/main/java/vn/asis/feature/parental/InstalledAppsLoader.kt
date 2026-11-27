package vn.asis.feature.parental

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class InstalledAppInfo(
    val packageName: String,
    val label: String,
    val isSuggestedEntertainment: Boolean
)

object InstalledAppsLoader {

    private val excludedPackages = setOf(
        "com.tcl.android.launcher",
        "com.android.settings",
        "com.android.systemui",
        "com.google.android.packageinstaller",
        "com.android.packageinstaller"
    )

    private val entertainmentKeywords = listOf(
        "youtube", "tiktok", "musically", "facebook", "instagram", "netflix",
        "roblox", "minecraft", "game", "kids", "bilibili", "zing", "spotify",
        "twitch", "brawl", "garena", "pubg", "freefire", "cartoon", "disney"
    )

    suspend fun loadLaunchableApps(context: Context): List<InstalledAppInfo> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = pm.queryIntentActivities(intent, 0)
        val ownPkg = context.packageName

        val map = linkedMapOf<String, InstalledAppInfo>()
        for (ri in resolved) {
            val pkg = ri.activityInfo?.packageName ?: continue
            if (pkg == ownPkg || pkg in excludedPackages) continue
            if (map.containsKey(pkg)) continue

            val label = runCatching { ri.loadLabel(pm).toString().trim() }
                .getOrDefault(pkg)
                .ifEmpty { pkg }
            val lower = "$pkg $label".lowercase()
            val suggested = entertainmentKeywords.any { lower.contains(it) }
            map[pkg] = InstalledAppInfo(
                packageName = pkg,
                label = label,
                isSuggestedEntertainment = suggested
            )
        }
        map.values.sortedBy { it.label.lowercase() }
    }
}
