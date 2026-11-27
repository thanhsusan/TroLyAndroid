package vn.asis.assistant.update

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import vn.asis.core.common.AsisLog
import vn.asis.core.data.SettingsRepository
import java.io.File
import java.io.FileOutputStream

class AppUpdateManager(
    context: Context,
    private val client: OkHttpClient,
    private val settings: SettingsRepository
) {
    private val appContext = context.applicationContext

    fun getCurrentVersionCode(): Long {
        return try {
            val pi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.packageManager.getPackageInfo(
                    appContext.packageName,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                appContext.packageManager.getPackageInfo(appContext.packageName, 0)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pi.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                pi.versionCode.toLong()
            }
        } catch (_: Throwable) {
            1L
        }
    }

    fun getCurrentVersionName(): String {
        return try {
            val pi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.packageManager.getPackageInfo(
                    appContext.packageName,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                appContext.packageManager.getPackageInfo(appContext.packageName, 0)
            }
            pi.versionName ?: "1.0.0"
        } catch (_: Throwable) {
            "1.0.0"
        }
    }

    suspend fun getCachedUpdateIfNewer(): RemoteVersionInfo? {
        val raw = settings.cachedRemoteVersionJson.first()
        if (raw.isBlank()) return null
        val parsed = parseVersionJson(raw) ?: return null
        return if (parsed.versionCode > getCurrentVersionCode() && parsed.apkUrl.isNotBlank()) parsed else null
    }

    suspend fun checkForUpdate(): UpdateCheckResult = withContext(Dispatchers.IO) {
        val url = settings.remoteVersionUrl.first().trim()
        if (url.isEmpty()) {
            return@withContext UpdateCheckResult.Error("Chưa cấu hình URL version.json")
        }

        val raw = RemoteConfigManager.fetchTextNoCache(client, url)
            ?: return@withContext UpdateCheckResult.Error("Không thể kết nối GitHub để kiểm tra cập nhật.")

        val remote = parseVersionJson(raw)
            ?: return@withContext UpdateCheckResult.Error("File version.json trên GitHub không hợp lệ.")

        settings.setCachedRemoteVersionJson(raw, System.currentTimeMillis())
        val localCode = getCurrentVersionCode()
        val localName = getCurrentVersionName()
        return@withContext if (remote.versionCode > localCode && remote.apkUrl.isNotBlank()) {
            AsisLog.i("Update available: remote=${remote.versionCode} (${remote.versionName}) > local=$localCode")
            UpdateCheckResult.UpdateAvailable(remote)
        } else {
            UpdateCheckResult.UpToDate(localCode, localName)
        }
    }

    suspend fun downloadApk(
        apkUrl: String,
        onProgress: (Int) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val dir = File(appContext.cacheDir, "updates").apply { mkdirs() }
        val targetFile = File(dir, "TroLyAndroid-update.apk")
        if (targetFile.exists()) targetFile.delete()

        val req = Request.Builder()
            .url(apkUrl)
            .header("User-Agent", "TroLyAndroid-ASIS/1.0")
            .get()
            .build()

        try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(
                        IllegalStateException("Tải APK thất bại (HTTP ${resp.code})")
                    )
                }
                val body = resp.body ?: return@withContext Result.failure(
                    IllegalStateException("Phản hồi tải APK trống")
                )
                val total = body.contentLength()
                var downloaded = 0L
                val buf = ByteArray(16 * 1024)
                var lastPct = -1

                body.byteStream().use { input ->
                    FileOutputStream(targetFile).use { fos ->
                        var read: Int
                        while (input.read(buf).also { read = it } != -1) {
                            fos.write(buf, 0, read)
                            downloaded += read
                            if (total > 0L) {
                                val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    withContext(Dispatchers.Main) { onProgress(pct) }
                                }
                            }
                        }
                    }
                }
            }

            if (targetFile.length() < MIN_VALID_APK_BYTES) {
                targetFile.delete()
                return@withContext Result.failure(
                    IllegalStateException("File APK tải về quá nhỏ hoặc không hợp lệ")
                )
            }

            val magic = ByteArray(2)
            targetFile.inputStream().use { it.read(magic) }
            if (magic[0] != 0x50.toByte() || magic[1] != 0x4B.toByte()) {
                targetFile.delete()
                return@withContext Result.failure(
                    IllegalStateException("File tải về không đúng định dạng APK")
                )
            }

            val archiveInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.packageManager.getPackageArchiveInfo(
                    targetFile.absolutePath,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                appContext.packageManager.getPackageArchiveInfo(targetFile.absolutePath, 0)
            }
            if (archiveInfo == null || archiveInfo.packageName != appContext.packageName) {
                targetFile.delete()
                return@withContext Result.failure(
                    IllegalStateException("APK tải về không khớp mã gói ${appContext.packageName}")
                )
            }

            AsisLog.i("Downloaded valid APK: ${targetFile.length()} bytes, pkg=${archiveInfo.packageName}")
            Result.success(targetFile)
        } catch (t: Throwable) {
            AsisLog.w("downloadApk error", t)
            if (targetFile.exists()) targetFile.delete()
            Result.failure(IllegalStateException("Lỗi tải APK: ${t.message ?: "mất kết nối"}"))
        }
    }

    fun canInstallPackages(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            appContext.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun openInstallPermissionSettings(activity: Activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${activity.packageName}")
            )
            activity.startActivity(intent)
        }
    }

    fun installApk(activity: Activity, apkFile: File): Boolean {
        if (!canInstallPackages()) return false
        val uri = FileProvider.getUriForFile(
            activity,
            "${activity.packageName}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        activity.startActivity(intent)
        return true
    }

    companion object {
        private const val MIN_VALID_APK_BYTES = 500_000L

        fun parseVersionJson(jsonText: String): RemoteVersionInfo? {
            return try {
                val obj = JSONObject(jsonText)
                val code = obj.optInt("versionCode", 0)
                val name = obj.optString("versionName", "").trim()
                val url = obj.optString("apkUrl", "").trim()
                if (code <= 0 || name.isBlank() || url.isBlank()) return null
                RemoteVersionInfo(
                    versionCode = code,
                    versionName = name,
                    apkUrl = url,
                    releaseNotes = obj.optString("releaseNotes", "").trim(),
                    mandatory = obj.optBoolean("mandatory", false)
                )
            } catch (_: Throwable) {
                null
            }
        }
    }
}
