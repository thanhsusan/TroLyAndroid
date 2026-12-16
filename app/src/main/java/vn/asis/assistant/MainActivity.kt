package vn.asis.assistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import vn.asis.assistant.service.AsisAppBlockerService
import vn.asis.assistant.service.AssistantService
import vn.asis.assistant.ui.settings.PinVerifyDialog
import vn.asis.assistant.ui.settings.verifyParentPin
import vn.asis.assistant.update.UpdateSectionCard
import vn.asis.core.common.AppMode
import vn.asis.core.common.AsisLog
import vn.asis.core.data.SecretStore
import vn.asis.core.voice.cloud.FptAiTtsProvider
import vn.asis.feature.parental.UsagePermissionHelper

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ensureAssistantRunningIfEnabled()
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFFFFFDF8)) {
                    SetupScreen()
                }
            }
        }
    }

    private fun ensureAssistantRunningIfEnabled() {
        val hasOverlay = Settings.canDrawOverlays(this)
        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasOverlay || !hasMic) return
        lifecycleScope.launch {
            if (appContainer.settings.assistantEnabled.first() && !AssistantService.isRunning.value) {
                AsisLog.i("Restoring AssistantService from saved enabled preference")
                ContextCompat.startForegroundService(
                    this@MainActivity,
                    AssistantService.intent(this@MainActivity, AssistantService.ACTION_START)
                )
            }
        }
    }
}

private data class DiagnosticSnapshot(
    val overlayGranted: Boolean = false,
    val micGranted: Boolean = false,
    val cameraGranted: Boolean = false,
    val notifGranted: Boolean = false,
    val batteryIgnored: Boolean = false,
    val usageGranted: Boolean = false,
    val ttsAvailable: Boolean = false,
    val ttsStatusCode: Int = TextToSpeech.LANG_MISSING_DATA,
    val sttAvailable: Boolean = false,
    val sttSupportDetail: String = "Đang kiểm tra…",
    val hasGeminiKey: Boolean = false,
    val activeTtsLabel: String = "Giọng mặc định Android",
    val activeMode: AppMode = AppMode.ADULT,
    val activeMemberName: String = "Mặc định",
    val usedSecToday: Int = 0,
    val dailyLimitMin: Int = 60
)

@Composable
private fun SetupScreen() {
    val context = LocalContext.current
    val container = remember { context.appContainer }
    val scope = rememberCoroutineScope()
    val serviceRunning by AssistantService.isRunning.collectAsStateWithLifecycle()

    var snapshot by remember { mutableStateOf(DiagnosticSnapshot()) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var showStopPinDialog by remember { mutableStateOf(false) }
    var hasCustomPin by remember { mutableStateOf(false) }

    fun triggerRefresh() {
        refreshTick++
    }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { triggerRefresh() }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { triggerRefresh() }

    val cameraLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted && AssistantService.isRunning.value) {
            ContextCompat.startForegroundService(
                context,
                AssistantService.intent(context, AssistantService.ACTION_UPGRADE)
            )
        }
        triggerRefresh()
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        triggerRefresh()
    }

    LaunchedEffect(refreshTick) {
        val pm = context.getSystemService(PowerManager::class.java)
        val overlay = Settings.canDrawOverlays(context)
        val mic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val camera = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val battery = pm.isIgnoringBatteryOptimizations(context.packageName)
        val usage = UsagePermissionHelper.hasUsageStatsPermission(context)
        val ttsOk = container.androidTts.isAvailable()
        val ttsCode = container.androidTts.languageStatus()
        val sttOk = container.sttProvider.isAvailable()
        val keyOk = !container.secretStore.get(SecretStore.GEMINI_API_KEY).isNullOrBlank()
        val hasFptKey = !container.secretStore.get(SecretStore.FPT_API_KEY).isNullOrBlank()
        container.settings.migrateDefaultTtsOfflineOnce(hasFptApiKey = hasFptKey)
        val providerId = container.settings.ttsProvider.first()
        val voiceId = container.settings.ttsVoice.first()
        val activeTts = if (providerId == FptAiTtsProvider.PROVIDER_ID) {
            val vName = FptAiTtsProvider.SUPPORTED_VOICES.firstOrNull { it.id == voiceId }?.displayName ?: "Miền Nam"
            "FPT.AI ($vName)"
        } else {
            "Giọng mặc định Android"
        }
        val profile = container.profileResolver.currentProfile()
        val memberCount = container.memberDao.getAll().size
        val embCount = container.faceEmbeddingDao.countAll()
        val usedSec = container.settings.getUsedSecondsToday()
        val limitMin = container.effectiveDailyLimitMinutes()

        snapshot = snapshot.copy(
            overlayGranted = overlay,
            micGranted = mic,
            cameraGranted = camera,
            notifGranted = notif,
            batteryIgnored = battery,
            usageGranted = usage,
            ttsAvailable = ttsOk,
            ttsStatusCode = ttsCode,
            sttAvailable = sttOk,
            hasGeminiKey = keyOk,
            activeTtsLabel = activeTts,
            activeMode = profile.mode,
            activeMemberName = profile.name,
            usedSecToday = usedSec,
            dailyLimitMin = limitMin
        )

        val sttDetail = container.sttProvider.checkVietnameseSupport()
        snapshot = snapshot.copy(sttSupportDetail = sttDetail)
        hasCustomPin = container.secretStore.hasPin()
        AsisLog.i(
            "Diag refresh: ttsAvailable=$ttsOk status=$ttsCode stt=$sttOk usage=$usage key=$keyOk members=$memberCount embs=$embCount"
        )
    }

    fun launchSafe(intent: Intent, fallbackMsg: String) {
        AsisAppBlockerService.allowSystemSettingsTemporarily()
        try {
            context.startActivity(intent)
        } catch (_: Throwable) {
            Toast.makeText(context, fallbackMsg, Toast.LENGTH_SHORT).show()
        }
    }

    fun performStopAssistant() {
        scope.launch { container.settings.setAssistantEnabled(false) }
        context.startService(
            AssistantService.intent(context, AssistantService.ACTION_STOP)
                .putExtra(AssistantService.EXTRA_PIN_VERIFIED, true)
        )
    }

    if (showStopPinDialog) {
        PinVerifyDialog(
            title = "Nhập PIN để tắt trợ lý",
            hasCustomPin = hasCustomPin,
            onVerify = { pin -> verifyParentPin(container.secretStore, pin) },
            onVerified = {
                showStopPinDialog = false
                performStopAssistant()
            },
            onDismiss = { showStopPinDialog = false }
        )
    }

    Scaffold(
        containerColor = Color(0xFFFFFDF8)
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "ASIS Trợ Lý — Thiết lập & Trạng thái",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF263238)
            )

            Text(
                text = if (serviceRunning) "Trạng thái dịch vụ nền: Đang chạy" else "Trạng thái dịch vụ nền: Chưa bật",
                style = MaterialTheme.typography.titleSmall,
                color = if (serviceRunning) Color(0xFF2E7D32) else Color(0xFF546E7A),
                fontWeight = FontWeight.SemiBold
            )

            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF3E0)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val modeLabel = when (snapshot.activeMode) {
                        AppMode.CHILD -> "Trẻ em (đang giám sát)"
                        AppMode.ADULT -> "Người lớn (không giới hạn)"
                        AppMode.GUEST -> "Khách (an toàn, không trừ giờ)"
                    }
                    Text(
                        text = "Chế độ: $modeLabel • ${snapshot.activeMemberName}",
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFFE65100)
                    )
                    Text(
                        text = "Giọng đọc: ${snapshot.activeTtsLabel}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = "Đã dùng hôm nay: ${snapshot.usedSecToday / 60} phút ${snapshot.usedSecToday % 60} giây / ${snapshot.dailyLimitMin} phút",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = {
                        scope.launch { container.settings.setAssistantEnabled(true) }
                        ContextCompat.startForegroundService(
                            context,
                            AssistantService.intent(context, AssistantService.ACTION_START)
                        )
                    },
                    enabled = snapshot.overlayGranted && snapshot.micGranted,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF6C00)),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Bật trợ lý")
                }

                OutlinedButton(
                    onClick = {
                        if (snapshot.activeMode == AppMode.CHILD) {
                            showStopPinDialog = true
                        } else {
                            performStopAssistant()
                        }
                    },
                    enabled = serviceRunning,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Tắt trợ lý")
                }

                OutlinedButton(
                    onClick = { context.startActivity(Intent(context, SettingsActivity::class.java)) },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Phụ huynh")
                }
            }

            if (!snapshot.overlayGranted || !snapshot.micGranted) {
                Text(
                    text = "Cần cấp quyền Hiển thị trên ứng dụng khác và Micro để bật bong bóng trợ lý.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFC62828)
                )
            }

            UpdateSectionCard(
                title = "Cập nhật ứng dụng & Cấu hình từ xa",
                onConfigSynced = { triggerRefresh() }
            )

            DiagnosticCard(
                title = "1. Hiển thị trên ứng dụng khác",
                ok = snapshot.overlayGranted,
                subtitle = if (snapshot.overlayGranted) "Đã cấp quyền vẽ bong bóng & màn hình khóa" else "Chưa cấp quyền overlay",
                primaryButtonText = if (snapshot.overlayGranted) "Kiểm tra" else "Cấp quyền"
            ) {
                launchSafe(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")),
                    "Không mở được cài đặt Overlay"
                )
            }

            DiagnosticCard(
                title = "2. Quyền Micro",
                ok = snapshot.micGranted,
                subtitle = if (snapshot.micGranted) "Đã cấp quyền thu âm" else "Cần quyền Micro để nghe giọng nói",
                primaryButtonText = if (snapshot.micGranted) "Đã cấp" else "Cấp quyền",
                primaryEnabled = !snapshot.micGranted
            ) {
                micLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }

            DiagnosticCard(
                title = "3. Quyền Thông báo",
                ok = snapshot.notifGranted,
                subtitle = if (snapshot.notifGranted) "Đã bật thông báo dịch vụ nền" else "Cần bật để hiện thanh điều khiển nhanh",
                primaryButtonText = if (snapshot.notifGranted) "Đã cấp" else "Cấp quyền",
                primaryEnabled = !snapshot.notifGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
            ) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }

            DiagnosticCard(
                title = "4. Bỏ tối ưu hóa pin",
                ok = snapshot.batteryIgnored,
                subtitle = if (snapshot.batteryIgnored) {
                    "Đã cho phép chạy nền không giới hạn. Hãy kiểm tra thêm mục Tự khởi chạy trong Cài đặt pin TCL."
                } else {
                    "Khuyên tắt tối ưu pin và bật Tự khởi chạy/Chạy nền trong cài đặt máy TCL để không bị tắt bong bóng."
                },
                primaryButtonText = if (snapshot.batteryIgnored) "Xem lại" else "Tắt giới hạn"
            ) {
                AsisAppBlockerService.allowSystemSettingsTemporarily()
                val req = Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:${context.packageName}")
                )
                try {
                    context.startActivity(req)
                } catch (_: Throwable) {
                    launchSafe(
                        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                        "Không mở được cài đặt pin"
                    )
                }
            }

            DiagnosticCard(
                title = "5. Giọng đọc tiếng Việt (TTS)",
                ok = snapshot.ttsAvailable,
                subtitle = if (snapshot.ttsAvailable) {
                    "Sẵn sàng đọc tiếng Việt (mã trạng thái: ${snapshot.ttsStatusCode})"
                } else {
                    "Chưa có dữ liệu giọng vi-VN (mã: ${snapshot.ttsStatusCode}). Hãy tải gói Tiếng Việt trong Google TTS."
                },
                primaryButtonText = "Tải giọng Tiếng Việt",
                secondaryButtonText = "Mở cài đặt TTS",
                onSecondaryClick = {
                    launchSafe(Intent("com.android.settings.TTS_SETTINGS"), "Không mở được cài đặt TTS")
                }
            ) {
                launchSafe(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA), "Không mở được trình tải dữ liệu TTS")
            }

            DiagnosticCard(
                title = "6. Nhận dạng giọng nói tiếng Việt (STT)",
                ok = snapshot.sttAvailable,
                subtitle = snapshot.sttSupportDetail,
                primaryButtonText = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) "Tải gói nhận dạng vi-VN" else "Làm mới"
            ) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val ok = container.sttProvider.triggerVietnameseDownload()
                    Toast.makeText(
                        context,
                        if (ok) "Đã gửi yêu cầu tải gói tiếng Việt" else "Không hỗ trợ tải tự động trên bộ này",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                triggerRefresh()
            }

            DiagnosticCard(
                title = "7. Gemini API Key",
                ok = snapshot.hasGeminiKey,
                subtitle = if (snapshot.hasGeminiKey) "Đã mã hóa và lưu trên thiết bị" else "Chưa nhập khóa API Gemini",
                primaryButtonText = "Mở Cài đặt"
            ) {
                context.startActivity(Intent(context, SettingsActivity::class.java))
            }

            DiagnosticCard(
                title = "8. Quyền Theo dõi ứng dụng (Usage Access)",
                ok = snapshot.usageGranted,
                subtitle = if (snapshot.usageGranted) {
                    "Đã cấp quyền đo thời gian sử dụng ứng dụng cho Chế độ Trẻ em"
                } else {
                    "Cần cấp quyền Truy cập dữ liệu sử dụng để đếm giờ chơi và khóa khi hết giờ"
                },
                primaryButtonText = if (snapshot.usageGranted) "Kiểm tra" else "Cấp quyền"
            ) {
                AsisAppBlockerService.allowSystemSettingsTemporarily()
                try {
                    context.startActivity(UsagePermissionHelper.usageAccessSettingsIntent(context))
                } catch (_: Throwable) {
                    launchSafe(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS), "Không mở được cài đặt Usage Access")
                }
            }

            DiagnosticCard(
                title = "9. Quyền Camera (nhận diện khuôn mặt)",
                ok = snapshot.cameraGranted,
                subtitle = if (snapshot.cameraGranted) {
                    "Đã cấp quyền camera trước để nhận diện thành viên gia đình cục bộ"
                } else {
                    "Cần quyền Camera để tự động nhận diện thành viên khi mở khóa và định kỳ"
                },
                primaryButtonText = if (snapshot.cameraGranted) "Đã cấp" else "Cấp quyền",
                primaryEnabled = !snapshot.cameraGranted
            ) {
                cameraLauncher.launch(Manifest.permission.CAMERA)
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun DiagnosticCard(
    title: String,
    ok: Boolean,
    subtitle: String,
    primaryButtonText: String,
    primaryEnabled: Boolean = true,
    secondaryButtonText: String? = null,
    onSecondaryClick: (() -> Unit)? = null,
    onPrimaryClick: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (ok) "✓ Đạt" else "✗ Thiếu",
                    color = if (ok) Color(0xFF2E7D32) else Color(0xFFC62828),
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFF455A64)
            )
            Spacer(modifier = Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onPrimaryClick,
                    enabled = primaryEnabled
                ) {
                    Text(primaryButtonText)
                }
                if (secondaryButtonText != null && onSecondaryClick != null) {
                    OutlinedButton(onClick = onSecondaryClick) {
                        Text(secondaryButtonText)
                    }
                }
            }
        }
    }
}
