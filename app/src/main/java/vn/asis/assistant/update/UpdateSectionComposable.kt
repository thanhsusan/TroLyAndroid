package vn.asis.assistant.update

import android.app.Activity
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import vn.asis.assistant.appContainer
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun UpdateSectionCard(
    title: String = "Cập nhật ứng dụng & Cấu hình từ xa",
    onConfigSynced: (RemoteConfig) -> Unit = {}
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val container = remember { context.appContainer }
    val scope = rememberCoroutineScope()

    val remoteConfig by container.remoteConfigManager.config.collectAsState()
    val localVersionCode = remember { container.appUpdateManager.getCurrentVersionCode() }
    val localVersionName = remember { container.appUpdateManager.getCurrentVersionName() }

    var pendingUpdate by remember { mutableStateOf<RemoteVersionInfo?>(null) }
    var lastSyncMs by remember { mutableStateOf(0L) }
    var statusNote by remember { mutableStateOf<String?>(null) }
    var isSyncing by remember { mutableStateOf(false) }
    var isCheckingUpdate by remember { mutableStateOf(false) }

    var downloadingInfo by remember { mutableStateOf<RemoteVersionInfo?>(null) }
    var downloadProgress by remember { mutableIntStateOf(0) }

    var pendingApkFile by remember { mutableStateOf<File?>(null) }
    var showInstallPermDialog by remember { mutableStateOf(false) }
    var showEditUrlsDialog by remember { mutableStateOf(false) }

    fun triggerApkInstall(file: File) {
        if (activity == null) return
        if (!container.appUpdateManager.canInstallPackages()) {
            pendingApkFile = file
            showInstallPermDialog = true
            return
        }
        pendingApkFile = null
        container.appUpdateManager.installApk(activity, file)
    }

    fun startOneTapUpdate(info: RemoteVersionInfo) {
        if (downloadingInfo != null) return
        downloadingInfo = info
        downloadProgress = 0
        scope.launch {
            val res = container.appUpdateManager.downloadApk(info.apkUrl) { pct ->
                downloadProgress = pct
            }
            downloadingInfo = null
            res.fold(
                onSuccess = { apkFile -> triggerApkInstall(apkFile) },
                onFailure = { err ->
                    statusNote = err.message ?: "Tải APK thất bại"
                    Toast.makeText(context, statusNote, Toast.LENGTH_LONG).show()
                }
            )
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val file = pendingApkFile
        if (file != null && file.exists() && container.appUpdateManager.canInstallPackages() && activity != null) {
            showInstallPermDialog = false
            pendingApkFile = null
            container.appUpdateManager.installApk(activity, file)
        }
    }

    LaunchedEffect(Unit) {
        lastSyncMs = container.settings.lastRemoteConfigSyncMs.first()
        pendingUpdate = container.appUpdateManager.getCachedUpdateIfNewer()
        if (container.remoteConfigManager.syncNow() is RemoteSyncResult.Success) {
            lastSyncMs = container.settings.lastRemoteConfigSyncMs.first()
            onConfigSynced(container.remoteConfigManager.config.value)
        }
        when (val upd = container.appUpdateManager.checkForUpdate()) {
            is UpdateCheckResult.UpdateAvailable -> pendingUpdate = upd.info
            is UpdateCheckResult.UpToDate -> pendingUpdate = null
            is UpdateCheckResult.Error -> Unit
        }
    }

    if (downloadingInfo != null) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Đang tải bản v${downloadingInfo!!.versionName}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    LinearProgressIndicator(
                        progress = { (downloadProgress / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("Tiến trình tải từ GitHub: $downloadProgress%")
                }
            },
            confirmButton = {}
        )
    }

    if (showInstallPermDialog && pendingApkFile != null) {
        AlertDialog(
            onDismissRequest = { showInstallPermDialog = false },
            title = { Text("Cấp quyền cài đặt cập nhật") },
            text = {
                Text("Android yêu cầu bật 'Cho phép từ nguồn này' cho ASIS Trợ Lý để tự cài bản cập nhật. Sau khi gạt bật, bạn chỉ cần bấm Quay lại.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showInstallPermDialog = false
                        activity?.let { container.appUpdateManager.openInstallPermissionSettings(it) }
                    }
                ) {
                    Text("Mở Cài đặt")
                }
            },
            dismissButton = {
                TextButton(onClick = { showInstallPermDialog = false }) {
                    Text("Để sau")
                }
            }
        )
    }

    if (showEditUrlsDialog) {
        var configUrlInput by remember { mutableStateOf("") }
        var versionUrlInput by remember { mutableStateOf("") }
        LaunchedEffect(showEditUrlsDialog) {
            configUrlInput = container.settings.remoteConfigUrl.first()
            versionUrlInput = container.settings.remoteVersionUrl.first()
        }
        AlertDialog(
            onDismissRequest = { showEditUrlsDialog = false },
            title = { Text("Nguồn GitHub cập nhật (TroLyAndroid)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = configUrlInput,
                        onValueChange = { configUrlInput = it },
                        label = { Text("URL config.json") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = versionUrlInput,
                        onValueChange = { versionUrlInput = it },
                        label = { Text("URL version.json") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        scope.launch {
                            container.settings.setRemoteConfigUrl(configUrlInput)
                            container.settings.setRemoteVersionUrl(versionUrlInput)
                            showEditUrlsDialog = false
                            Toast.makeText(context, "Đã lưu nguồn GitHub mới", Toast.LENGTH_SHORT).show()
                        }
                    }
                ) {
                    Text("Lưu")
                }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = {
                            scope.launch {
                                container.settings.resetRemoteUrlsToDefault()
                                showEditUrlsDialog = false
                                Toast.makeText(context, "Đã khôi phục nguồn mặc định", Toast.LENGTH_SHORT).show()
                            }
                        }
                    ) {
                        Text("Mặc định")
                    }
                    TextButton(onClick = { showEditUrlsDialog = false }) {
                        Text("Hủy")
                    }
                }
            }
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        if (remoteConfig.announcement.isNotBlank()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFFE3F2FD)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "📢 ${remoteConfig.announcement}",
                    color = Color(0xFF0D47A1),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        val upd = pendingUpdate
        if (upd != null) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFFE8F5E9)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "🚀 Có bản cập nhật mới v${upd.versionName} (Build ${upd.versionCode})",
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF1B5E20)
                    )
                    if (upd.releaseNotes.isNotBlank()) {
                        Text(
                            text = upd.releaseNotes,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF2E7D32)
                        )
                    }
                    Button(
                        onClick = { startOneTapUpdate(upd) },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Cập nhật ngay (1 chạm)")
                    }
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = Color.White),
            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, fontWeight = FontWeight.Bold)
                val syncTimeText = if (lastSyncMs > 0L) {
                    SimpleDateFormat("HH:mm dd/MM", Locale.getDefault()).format(Date(lastSyncMs))
                } else {
                    "Chưa đồng bộ"
                }
                Text(
                    text = "Phiên bản hiện tại: v$localVersionName (Build $localVersionCode) • Cấu hình từ xa: v${remoteConfig.configVersion} ($syncTimeText)",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF546E7A)
                )
                if (statusNote != null) {
                    Text(
                        text = statusNote!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF37474F)
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        enabled = !isSyncing,
                        onClick = {
                            scope.launch {
                                isSyncing = true
                                statusNote = "Đang đồng bộ config.json từ GitHub…"
                                when (val res = container.remoteConfigManager.syncNow()) {
                                    is RemoteSyncResult.Success -> {
                                        lastSyncMs = container.settings.lastRemoteConfigSyncMs.first()
                                        onConfigSynced(res.config)
                                        statusNote = "Đã đồng bộ cấu hình từ xa v${res.config.configVersion}"
                                        Toast.makeText(context, statusNote, Toast.LENGTH_SHORT).show()
                                    }
                                    is RemoteSyncResult.Error -> {
                                        statusNote = res.message
                                        Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                                    }
                                }
                                isSyncing = false
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (isSyncing) "Đang đồng bộ…" else "☁ Đồng bộ cấu hình")
                    }

                    OutlinedButton(
                        enabled = !isCheckingUpdate,
                        onClick = {
                            scope.launch {
                                isCheckingUpdate = true
                                statusNote = "Đang kiểm tra phiên bản mới trên GitHub…"
                                when (val res = container.appUpdateManager.checkForUpdate()) {
                                    is UpdateCheckResult.UpdateAvailable -> {
                                        pendingUpdate = res.info
                                        statusNote = "Tìm thấy bản mới v${res.info.versionName}!"
                                        startOneTapUpdate(res.info)
                                    }
                                    is UpdateCheckResult.UpToDate -> {
                                        pendingUpdate = null
                                        statusNote = "Bạn đang dùng bản mới nhất (v${res.localVersionName})"
                                        Toast.makeText(context, statusNote, Toast.LENGTH_SHORT).show()
                                    }
                                    is UpdateCheckResult.Error -> {
                                        statusNote = res.message
                                        Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                                    }
                                }
                                isCheckingUpdate = false
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (isCheckingUpdate) "Đang kiểm tra…" else "⬇ Kiểm tra cập nhật")
                    }
                }

                TextButton(
                    onClick = { showEditUrlsDialog = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("⚙ Nguồn GitHub (thanhsusan/TroLyAndroid)")
                }
            }
        }
    }
    Spacer(modifier = Modifier.height(2.dp))
}
