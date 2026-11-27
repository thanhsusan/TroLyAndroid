package vn.asis.assistant

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import vn.asis.assistant.service.AsisAppBlockerService
import vn.asis.assistant.service.AssistantService
import vn.asis.assistant.update.UpdateSectionCard
import vn.asis.core.brain.ConversationContext
import vn.asis.core.brain.LlmReply
import vn.asis.core.common.AppMode
import vn.asis.core.common.MemberProfile
import vn.asis.core.data.AppRuleEntity
import vn.asis.core.data.SecretStore
import vn.asis.core.data.SettingsRepository
import vn.asis.core.voice.TtsResult
import vn.asis.core.voice.cloud.FptAiTtsProvider
import vn.asis.feature.parental.InstalledAppInfo
import vn.asis.feature.parental.InstalledAppsLoader
import java.security.SecureRandom
import java.util.Locale

class SettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFFFFFDF8)) {
                    ParentalSettingsEntry(onBack = { finish() })
                }
            }
        }
    }
}

@Composable
private fun ParentalSettingsEntry(onBack: () -> Unit) {
    val context = LocalContext.current
    val container = remember { context.appContainer }
    var checkingPin by remember { mutableStateOf(true) }
    var needsPin by remember { mutableStateOf(false) }
    var unlocked by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        needsPin = container.secretStore.hasPin()
        unlocked = !needsPin
        checkingPin = false
    }

    if (checkingPin) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Đang kiểm tra bảo mật…")
        }
    } else if (!unlocked) {
        PinGateScreen(
            onVerify = { pin -> container.secretStore.verifyPin(pin) },
            onUnlocked = { unlocked = true },
            onCancel = onBack
        )
    } else {
        SettingsScreen(onBack = onBack)
    }
}

@Composable
private fun PinGateScreen(
    onVerify: suspend (String) -> Boolean,
    onUnlocked: () -> Unit,
    onCancel: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var entered by remember { mutableStateOf("") }
    var failedCount by remember { mutableIntStateOf(0) }
    var lockoutUntil by remember { mutableStateOf(0L) }
    var lockoutRemaining by remember { mutableIntStateOf(0) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(lockoutUntil) {
        while (lockoutUntil > System.currentTimeMillis()) {
            lockoutRemaining = (((lockoutUntil - System.currentTimeMillis()) / 1000L) + 1).toInt()
            delay(500L)
        }
        lockoutRemaining = 0
    }

    fun pressDigit(digit: String) {
        if (lockoutRemaining > 0) return
        if (entered.length >= 4) return
        val next = entered + digit
        entered = next
        errorMsg = null
        if (next.length == 4) {
            scope.launch {
                if (onVerify(next)) {
                    onUnlocked()
                } else {
                    failedCount++
                    entered = ""
                    if (failedCount >= 5) {
                        lockoutUntil = System.currentTimeMillis() + 60_000L
                        failedCount = 0
                        errorMsg = "Nhập sai 5 lần, tạm khóa 60 giây"
                    } else {
                        errorMsg = "Mã PIN không đúng ($failedCount/5)"
                    }
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = "Nhập mã PIN Phụ huynh",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = (0 until 4).joinToString("   ") { if (it < entered.length) "●" else "○" },
            fontSize = 28.sp,
            color = Color(0xFFEF6C00),
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.height(8.dp))
        if (lockoutRemaining > 0) {
            Text("Vui lòng chờ ${lockoutRemaining}s để thử lại", color = Color(0xFFC62828))
        } else if (errorMsg != null) {
            Text(errorMsg!!, color = Color(0xFFC62828))
        } else {
            Text("Nhập 4 chữ số để mở Cài đặt", color = Color(0xFF607D8B))
        }
        Spacer(modifier = Modifier.height(24.dp))

        val rows = listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
            listOf("Thoát", "0", "Xóa")
        )
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { key ->
                    OutlinedButton(
                        onClick = {
                            when (key) {
                                "Thoát" -> onCancel()
                                "Xóa" -> if (entered.isNotEmpty()) entered = entered.dropLast(1)
                                else -> pressDigit(key)
                            }
                        },
                        modifier = Modifier
                            .width(90.dp)
                            .height(58.dp)
                    ) {
                        Text(key, fontSize = if (key.length == 1) 20.sp else 14.sp)
                    }
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
        }
    }
}

@Composable
private fun SettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val container = remember { context.appContainer }
    val scope = rememberCoroutineScope()

    // PIN state
    var hasPin by remember { mutableStateOf(false) }
    var newPinInput by remember { mutableStateOf("") }

    // Voice & FPT.AI state
    var selectedTtsProvider by remember { mutableStateOf(SettingsRepository.DEFAULT_TTS_PROVIDER) }
    var selectedTtsVoice by remember { mutableStateOf(SettingsRepository.DEFAULT_TTS_VOICE) }
    var fptKeyInput by remember { mutableStateOf("") }
    var showFptKey by remember { mutableStateOf(false) }
    var savedFptHint by remember { mutableStateOf<String?>(null) }
    var speechRate by remember { mutableFloatStateOf(1.0f) }
    var ttsTestStatus by remember { mutableStateOf<String?>(null) }

    // Parental control state
    var selectedMode by remember { mutableStateOf(AppMode.ADULT) }
    var dailyLimitMin by remember { mutableIntStateOf(SettingsRepository.DEFAULT_DAILY_LIMIT_MIN) }
    var blinkReminderMin by remember { mutableIntStateOf(SettingsRepository.DEFAULT_BLINK_REMINDER_MIN) }
    var breakDurationMin by remember { mutableIntStateOf(SettingsRepository.DEFAULT_BREAK_DURATION_MIN) }
    var usedSecondsToday by remember { mutableIntStateOf(0) }
    var controlledCount by remember { mutableIntStateOf(0) }
    var instantAppBlockEnabled by remember { mutableStateOf(true) }
    var accessibilityEnabled by remember { mutableStateOf(AsisAppBlockerService.isServiceEnabled(context)) }
    var showAppPicker by remember { mutableStateOf(false) }

    // Gemini & Persona state
    var apiKeyInput by remember { mutableStateOf("") }
    var showApiKey by remember { mutableStateOf(false) }
    var savedKeyHint by remember { mutableStateOf<String?>(null) }
    var modelInput by remember { mutableStateOf(SettingsRepository.DEFAULT_GEMINI_MODEL) }
    var honorificInput by remember { mutableStateOf("bạn") }
    var pronounInput by remember { mutableStateOf("mình") }
    var geminiTestResult by remember { mutableStateOf<String?>(null) }
    var isTestingGemini by remember { mutableStateOf(false) }
    var availableModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var isLoadingModels by remember { mutableStateOf(false) }

    // Family members & face recognition state
    var faceRecEnabled by remember { mutableStateOf(true) }
    var collectUnknownFaces by remember { mutableStateOf(true) }
    var faceScanIntervalMin by remember { mutableIntStateOf(SettingsRepository.DEFAULT_FACE_SCAN_INTERVAL_MIN) }
    var memberCount by remember { mutableIntStateOf(0) }
    var showDeleteAllMembersConfirm by remember { mutableStateOf(false) }

    // Remote report state
    var remoteReportEnabled by remember { mutableStateOf(false) }
    var ntfyTopicInput by remember { mutableStateOf("") }
    var telegramTokenInput by remember { mutableStateOf("") }
    var showTelegramToken by remember { mutableStateOf(false) }
    var savedTelegramHint by remember { mutableStateOf<String?>(null) }
    var telegramChatIdInput by remember { mutableStateOf("") }
    var remoteReportIntervalMin by remember { mutableIntStateOf(SettingsRepository.DEFAULT_REMOTE_REPORT_INTERVAL_MIN) }
    var remoteTestResult by remember { mutableStateOf<String?>(null) }
    var isTestingReport by remember { mutableStateOf(false) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        accessibilityEnabled = AsisAppBlockerService.isServiceEnabled(context)
        scope.launch {
            memberCount = container.memberDao.getAll().size
        }
    }

    LaunchedEffect(Unit) {
        hasPin = container.secretStore.hasPin()
        val existingGemini = container.secretStore.get(SecretStore.GEMINI_API_KEY)
        savedKeyHint = existingGemini?.takeIf { it.isNotBlank() }?.let {
            val tail = if (it.length >= 4) it.takeLast(4) else it
            "Đã lưu: ••••$tail (để trống nếu giữ nguyên)"
        }
        val existingFpt = container.secretStore.get(SecretStore.FPT_API_KEY)
        savedFptHint = existingFpt?.takeIf { it.isNotBlank() }?.let {
            val tail = if (it.length >= 4) it.takeLast(4) else it
            "Đã lưu: ••••$tail (để trống nếu giữ nguyên)"
        }
        val existingTg = container.secretStore.get(SecretStore.TELEGRAM_BOT_TOKEN)
        savedTelegramHint = existingTg?.takeIf { it.isNotBlank() }?.let {
            val tail = if (it.length >= 4) it.takeLast(4) else it
            "Đã lưu: ••••$tail (để trống nếu giữ nguyên)"
        }
        selectedTtsProvider = container.settings.ttsProvider.first()
        selectedTtsVoice = container.settings.ttsVoice.first() ?: SettingsRepository.DEFAULT_TTS_VOICE
        speechRate = container.settings.speechRate.first()

        selectedMode = container.settings.testMode.first()
        dailyLimitMin = container.settings.dailyLimitMinutes.first()
        blinkReminderMin = container.settings.blinkReminderMinutes.first()
        breakDurationMin = container.settings.breakDurationMinutes.first()
        usedSecondsToday = container.settings.getUsedSecondsToday()
        controlledCount = container.appRuleDao.getControlledPackages().size
        instantAppBlockEnabled = container.settings.instantAppBlockEnabled.first()
        accessibilityEnabled = AsisAppBlockerService.isServiceEnabled(context)

        modelInput = container.settings.geminiModel.first()
        honorificInput = container.settings.userHonorific.first()
        pronounInput = container.settings.assistantPronoun.first()

        faceRecEnabled = container.settings.faceRecognitionEnabled.first()
        collectUnknownFaces = container.settings.collectUnknownFaces.first()
        faceScanIntervalMin = container.settings.faceScanIntervalMin.first()
        memberCount = container.memberDao.getAll().size

        remoteReportEnabled = container.settings.remoteReportEnabled.first()
        ntfyTopicInput = container.settings.ntfyTopic.first()
        telegramChatIdInput = container.settings.telegramChatId.first()
        remoteReportIntervalMin = container.settings.remoteReportIntervalMin.first()
    }

    suspend fun persistSettings() {
        val trimmedGemini = apiKeyInput.trim()
        if (trimmedGemini.isNotEmpty()) {
            container.secretStore.put(SecretStore.GEMINI_API_KEY, trimmedGemini)
            val tail = if (trimmedGemini.length >= 4) trimmedGemini.takeLast(4) else trimmedGemini
            savedKeyHint = "Đã lưu: ••••$tail (để trống nếu giữ nguyên)"
            apiKeyInput = ""
        }
        val trimmedFpt = fptKeyInput.trim()
        if (trimmedFpt.isNotEmpty()) {
            container.secretStore.put(SecretStore.FPT_API_KEY, trimmedFpt)
            val tail = if (trimmedFpt.length >= 4) trimmedFpt.takeLast(4) else trimmedFpt
            savedFptHint = "Đã lưu: ••••$tail (để trống nếu giữ nguyên)"
            fptKeyInput = ""
        }
        val trimmedTg = telegramTokenInput.trim()
        if (trimmedTg.isNotEmpty()) {
            container.secretStore.put(SecretStore.TELEGRAM_BOT_TOKEN, trimmedTg)
            val tail = if (trimmedTg.length >= 4) trimmedTg.takeLast(4) else trimmedTg
            savedTelegramHint = "Đã lưu: ••••$tail (để trống nếu giữ nguyên)"
            telegramTokenInput = ""
        }
        container.settings.setTtsProvider(selectedTtsProvider)
        container.settings.setTtsVoice(selectedTtsVoice)
        container.settings.setSpeechRate(speechRate)
        container.androidTts.speechRate = speechRate

        container.settings.setTestMode(selectedMode)
        container.settings.setDailyLimitMinutes(dailyLimitMin)
        container.settings.setBlinkReminderMinutes(blinkReminderMin)
        container.settings.setBreakDurationMinutes(breakDurationMin)
        container.settings.setInstantAppBlockEnabled(instantAppBlockEnabled)

        container.settings.setGeminiModel(modelInput)
        container.settings.setUserHonorific(honorificInput)
        container.settings.setAssistantPronoun(pronounInput)

        container.settings.setFaceRecognitionEnabled(faceRecEnabled)
        container.settings.setCollectUnknownFaces(collectUnknownFaces)
        container.settings.setFaceScanIntervalMin(faceScanIntervalMin)

        container.settings.setRemoteReportEnabled(remoteReportEnabled)
        container.settings.setNtfyTopic(ntfyTopicInput)
        container.settings.setTelegramChatId(telegramChatIdInput)
        container.settings.setRemoteReportIntervalMin(remoteReportIntervalMin)
    }

    if (showDeleteAllMembersConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteAllMembersConfirm = false },
            title = { Text("Xóa toàn bộ dữ liệu thành viên?") },
            text = {
                Text("Thao tác này sẽ xóa vĩnh viễn tất cả hồ sơ thành viên, mẫu khuôn mặt, sổ nhớ và lịch sử trò chuyện liên quan.")
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828)),
                    onClick = {
                        scope.launch {
                            container.memberRepository.deleteAllMembersData()
                            container.faceMatcher.invalidate()
                            container.presenceTracker.clear()
                            memberCount = 0
                            showDeleteAllMembersConfirm = false
                            Toast.makeText(context, "Đã xóa toàn bộ dữ liệu thành viên", Toast.LENGTH_SHORT).show()
                        }
                    }
                ) {
                    Text("Xóa hết")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteAllMembersConfirm = false }) {
                    Text("Hủy")
                }
            }
        )
    }

    if (showAppPicker) {
        AppPickerDialog(
            onDismiss = { showAppPicker = false },
            onSaved = { count ->
                controlledCount = count
                showAppPicker = false
            }
        )
    }

    Scaffold(containerColor = Color(0xFFFFFDF8)) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Cài đặt Phụ huynh (Giai đoạn 2)",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
                TextButton(onClick = onBack) {
                    Text("Đóng")
                }
            }

            // 1. PIN Protection
            Card(
                colors = CardDefaults.cardColors(containerColor = Color.White),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("1. Bảo vệ bằng mã PIN 4 số", fontWeight = FontWeight.Bold)
                    Text(
                        text = if (hasPin) "Trạng thái: Đang khóa Cài đặt bằng PIN 4 số." else "Chưa đặt mã PIN (mở khóa khẩn cấp mặc định là 0000).",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF546E7A)
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedTextField(
                            value = newPinInput,
                            onValueChange = { if (it.length <= 4 && it.all(Char::isDigit)) newPinInput = it },
                            label = { Text(if (hasPin) "PIN mới (4 số)" else "Đặt PIN 4 số") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                if (newPinInput.length != 4) {
                                    Toast.makeText(context, "Vui lòng nhập đủ 4 chữ số", Toast.LENGTH_SHORT).show()
                                } else {
                                    scope.launch {
                                        container.secretStore.setPin(newPinInput)
                                        hasPin = true
                                        newPinInput = ""
                                        Toast.makeText(context, "Đã lưu mã PIN Phụ huynh", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF6C00))
                        ) {
                            Text("Lưu PIN")
                        }
                        if (hasPin) {
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        container.secretStore.clearPin()
                                        hasPin = false
                                        Toast.makeText(context, "Đã tắt mã PIN", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            ) {
                                Text("Tắt PIN")
                            }
                        }
                    }
                }
            }

            // 2. Voice & FPT.AI Southern Vietnamese TTS
            Card(
                colors = CardDefaults.cardColors(containerColor = Color.White),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("2. Giọng đọc tiếng Việt & Giọng miền Nam", fontWeight = FontWeight.Bold)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = selectedTtsProvider == SettingsRepository.DEFAULT_TTS_PROVIDER,
                            onClick = { selectedTtsProvider = SettingsRepository.DEFAULT_TTS_PROVIDER }
                        )
                        Text("Giọng mặc định Android (Offline)")
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = selectedTtsProvider == FptAiTtsProvider.PROVIDER_ID,
                            onClick = { selectedTtsProvider = FptAiTtsProvider.PROVIDER_ID }
                        )
                        Text("FPT.AI (Giọng miền Nam tự nhiên)")
                    }

                    OutlinedTextField(
                        value = fptKeyInput,
                        onValueChange = { fptKeyInput = it },
                        label = { Text("FPT.AI API Key (lấy tại console.fpt.ai)") },
                        placeholder = { Text(savedFptHint ?: "Dán API Key FPT.AI") },
                        supportingText = savedFptHint?.let { hint -> { Text(hint) } },
                        singleLine = true,
                        visualTransformation = if (showFptKey) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            TextButton(onClick = { showFptKey = !showFptKey }) {
                                Text(if (showFptKey) "Ẩn" else "Hiện")
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (selectedTtsProvider == FptAiTtsProvider.PROVIDER_ID) {
                        Text("Chọn giọng đọc FPT.AI:", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FptAiTtsProvider.SUPPORTED_VOICES.forEach { v ->
                                FilterChip(
                                    selected = selectedTtsVoice == v.id,
                                    onClick = { selectedTtsVoice = v.id },
                                    label = { Text(v.displayName) }
                                )
                            }
                        }
                    }

                    Text(
                        text = "Tốc độ đọc: ${String.format(Locale.US, "%.2fx", speechRate)}",
                        fontWeight = FontWeight.Medium
                    )
                    Slider(
                        value = speechRate,
                        onValueChange = { speechRate = it },
                        valueRange = 0.7f..1.5f
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    persistSettings()
                                    ttsTestStatus = "Đang đọc thử…"
                                    val (usedId, res) = container.ttsRegistry.speakWithInfo(
                                        "Xin chào $honorificInput, $pronounInput là trợ lý ASIS đây ạ."
                                    )
                                    ttsTestStatus = when (res) {
                                        is TtsResult.Success -> {
                                            if (selectedTtsProvider == FptAiTtsProvider.PROVIDER_ID && usedId != FptAiTtsProvider.PROVIDER_ID) {
                                                "FPT.AI chưa sẵn sàng/lỗi mạng — đã tự fallback sang giọng Android"
                                            } else if (usedId == FptAiTtsProvider.PROVIDER_ID) {
                                                "Đang phát thành công bằng FPT.AI ($selectedTtsVoice)"
                                            } else {
                                                "Đang phát thành công bằng Giọng mặc định Android"
                                            }
                                        }
                                        is TtsResult.Cancelled -> "Đã dừng đọc"
                                        is TtsResult.Failure -> "Lỗi TTS: ${res.reason}"
                                    }
                                }
                            }
                        ) {
                            Text("Nghe thử giọng")
                        }
                    }
                    if (ttsTestStatus != null) {
                        Text(ttsTestStatus!!, style = MaterialTheme.typography.bodySmall, color = Color(0xFF455A64))
                    }
                }
            }

            // 3. Parental Control & Screen Time
            Card(
                colors = CardDefaults.cardColors(containerColor = Color.White),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("3. Kiểm soát giờ chơi & Chế độ mặc định khi chưa có thành viên", fontWeight = FontWeight.Bold)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = selectedMode == AppMode.ADULT,
                            onClick = { selectedMode = AppMode.ADULT }
                        )
                        Text("Người lớn (trợ lý công việc, không giới hạn giờ)")
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = selectedMode == AppMode.CHILD,
                            onClick = { selectedMode = AppMode.CHILD }
                        )
                        Text("Trẻ em (theo dõi app, nhắc chớp mắt & khóa hết giờ)")
                    }

                    MinuteSelectorRow(
                        label = "Thời lượng chơi mỗi ngày: $dailyLimitMin phút",
                        options = listOf(1, 15, 30, 60, 120),
                        selected = dailyLimitMin,
                        onSelect = { dailyLimitMin = it }
                    )
                    MinuteSelectorRow(
                        label = "Chu kỳ nhắc chớp mắt: $blinkReminderMin phút",
                        options = listOf(1, 10, 20, 30),
                        selected = blinkReminderMin,
                        onSelect = { blinkReminderMin = it }
                    )
                    MinuteSelectorRow(
                        label = "Thời gian nghỉ khi khóa màn hình: $breakDurationMin phút",
                        options = listOf(1, 5, 10, 15),
                        selected = breakDurationMin,
                        onSelect = { breakDurationMin = it }
                    )

                    Text(
                        text = "Đã dùng hôm nay: ${usedSecondsToday / 60} phút ${usedSecondsToday % 60} giây • Đang kiểm soát: $controlledCount ứng dụng",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF37474F)
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = { showAppPicker = true },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Chọn app kiểm soát ($controlledCount)")
                        }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    container.settings.resetUsedSecondsToday()
                                    usedSecondsToday = 0
                                    Toast.makeText(context, "Đã đặt lại giờ chơi hôm nay về 0", Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Reset giờ chơi")
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = {
                                if (!Settings.canDrawOverlays(context)) {
                                    Toast.makeText(context, "Cần cấp quyền Overlay trước", Toast.LENGTH_SHORT).show()
                                } else {
                                    scope.launch { persistSettings() }
                                    ContextCompat.startForegroundService(
                                        context,
                                        AssistantService.intent(context, AssistantService.ACTION_TEST_BLINK)
                                    )
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Test nhắc mắt")
                        }
                        OutlinedButton(
                            onClick = {
                                if (!Settings.canDrawOverlays(context)) {
                                    Toast.makeText(context, "Cần cấp quyền Overlay trước", Toast.LENGTH_SHORT).show()
                                } else {
                                    scope.launch { persistSettings() }
                                    ContextCompat.startForegroundService(
                                        context,
                                        AssistantService.intent(context, AssistantService.ACTION_TEST_LOCK)
                                    )
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Test màn hình khóa")
                        }
                    }

                    Button(
                        onClick = {
                            context.startActivity(Intent(context, UsageStatsActivity::class.java))
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1565C0)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Xem thống kê sử dụng (Ngày / 7 ngày)")
                    }

                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFF5F8FF)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Chặn ứng dụng tức thì (AccessibilityService)", fontWeight = FontWeight.SemiBold)
                                    Text(
                                        text = "Chỉ phát hiện tên gói ứng dụng vừa mở để đẩy về màn hình chính khi bé mở app bị cấm hoặc đã hết giờ; không đọc nội dung màn hình.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color(0xFF455A64)
                                    )
                                }
                                Switch(
                                    checked = instantAppBlockEnabled,
                                    onCheckedChange = { enabled ->
                                        instantAppBlockEnabled = enabled
                                        scope.launch { container.settings.setInstantAppBlockEnabled(enabled) }
                                    }
                                )
                            }
                            Text(
                                text = if (accessibilityEnabled) {
                                    "Trạng thái quyền Trợ năng: Đã bật"
                                } else {
                                    "Trạng thái quyền Trợ năng: Chưa bật (bấm nút bên dưới để bật 'ASIS Trợ Lý')"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = if (accessibilityEnabled) Color(0xFF2E7D32) else Color(0xFFE65100)
                            )
                            OutlinedButton(
                                onClick = {
                                    runCatching {
                                        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                                    }.onFailure {
                                        Toast.makeText(context, "Không mở được cài đặt Trợ năng", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            ) {
                                Text(if (accessibilityEnabled) "Kiểm tra cài đặt Trợ năng" else "Mở cài đặt Trợ năng")
                            }
                        }
                    }
                }
            }

            // 4. Gemini Brain & Persona
            Card(
                colors = CardDefaults.cardColors(containerColor = Color.White),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("4. Bộ não Gemini AI & Cách xưng hô", fontWeight = FontWeight.Bold)
                    Text(
                        text = "Lấy Gemini API Key tại aistudio.google.com/apikey.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF546E7A)
                    )

                    OutlinedTextField(
                        value = apiKeyInput,
                        onValueChange = { apiKeyInput = it },
                        label = { Text("Gemini API Key") },
                        placeholder = { Text(savedKeyHint ?: "Dán khóa API vào đây") },
                        supportingText = savedKeyHint?.let { hint -> { Text(hint) } },
                        singleLine = true,
                        visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            TextButton(onClick = { showApiKey = !showApiKey }) {
                                Text(if (showApiKey) "Ẩn" else "Hiện")
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = modelInput,
                        onValueChange = { modelInput = it },
                        label = { Text("Tên model Gemini") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                isLoadingModels = true
                                persistSettings()
                                val models = container.geminiBrain.listAvailableModels()
                                availableModels = models
                                if (models.isEmpty()) {
                                    Toast.makeText(
                                        context,
                                        "Không tải được danh sách model (kiểm tra mạng hoặc API key)",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                                isLoadingModels = false
                            }
                        },
                        enabled = !isLoadingModels
                    ) {
                        Text(if (isLoadingModels) "Đang tải model…" else "Tải danh sách model từ Google")
                    }

                    if (availableModels.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            availableModels.forEach { m ->
                                FilterChip(
                                    selected = modelInput.trim() == m,
                                    onClick = { modelInput = m },
                                    label = { Text(m) }
                                )
                            }
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedTextField(
                            value = honorificInput,
                            onValueChange = { honorificInput = it },
                            label = { Text("Cách gọi bạn (vd: Bin, bố)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = pronounInput,
                            onValueChange = { pronounInput = it },
                            label = { Text("Trợ lý tự xưng (vd: mình)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    isTestingGemini = true
                                    geminiTestResult = "Đang gọi Gemini ($modelInput)…"
                                    persistSettings()
                                    val profile = MemberProfile(
                                        name = honorificInput.ifBlank { "bạn" },
                                        honorific = honorificInput.ifBlank { "bạn" },
                                        assistantSelfPronoun = pronounInput.ifBlank { "mình" },
                                        mode = selectedMode
                                    )
                                    val reply = container.geminiBrain.reply(
                                        context = ConversationContext(profile = profile, history = emptyList()),
                                        userText = "Xin chào, bạn giới thiệu ngắn về mình nhé"
                                    )
                                    geminiTestResult = when (reply) {
                                        is LlmReply.Text -> "Thành công:\n${reply.text}"
                                        is LlmReply.Error -> "Lỗi (${reply.kind}): ${reply.message}"
                                    }
                                    isTestingGemini = false
                                }
                            },
                            enabled = !isTestingGemini,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Kiểm tra Gemini")
                        }

                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    container.chatRepository.clear()
                                    Toast.makeText(context, "Đã xóa lịch sử trò chuyện", Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Xóa lịch sử chat")
                        }
                    }

                    if (geminiTestResult != null) {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color(0xFFF5F5F5)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = geminiTestResult!!,
                                modifier = Modifier.padding(12.dp),
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
            }

            // 5. Family Members & Face Recognition
            Card(
                colors = CardDefaults.cardColors(containerColor = Color.White),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("5. Thành viên gia đình & Nhận diện khuôn mặt", fontWeight = FontWeight.Bold)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Bật nhận diện khuôn mặt cục bộ", fontWeight = FontWeight.Medium)
                            Text(
                                text = "Tự động nhận diện thành viên khi mở khóa và định kỳ để đổi chế độ & gọi tên.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF546E7A)
                            )
                        }
                        Switch(
                            checked = faceRecEnabled,
                            onCheckedChange = { enabled ->
                                faceRecEnabled = enabled
                                scope.launch { container.settings.setFaceRecognitionEnabled(enabled) }
                            }
                        )
                    }

                    MinuteSelectorRow(
                        label = "Chu kỳ quét camera tự động: $faceScanIntervalMin phút",
                        options = listOf(2, 5, 10, 15),
                        selected = faceScanIntervalMin,
                        onSelect = { min ->
                            faceScanIntervalMin = min
                            scope.launch { container.settings.setFaceScanIntervalMin(min) }
                        }
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Tự thu thập khuôn mặt lạ khi chơi để duyệt sau", fontWeight = FontWeight.Medium)
                            Text(
                                text = "Lưu ảnh cắt khuôn mặt nhỏ (~4 KB) trong máy để bạn gán vào hồ sơ khi rảnh.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF546E7A)
                            )
                        }
                        Switch(
                            checked = collectUnknownFaces,
                            onCheckedChange = { enabled ->
                                collectUnknownFaces = enabled
                                scope.launch { container.settings.setCollectUnknownFaces(enabled) }
                            }
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = {
                                scope.launch { persistSettings() }
                                context.startActivity(Intent(context, MembersActivity::class.java))
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00796B)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Quản lý thành viên ($memberCount)")
                        }
                        OutlinedButton(
                            onClick = { showDeleteAllMembersConfirm = true },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFC62828)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Xóa toàn bộ dữ liệu")
                        }
                    }
                }
            }

            // 6. Remote Usage Reports
            Card(
                colors = CardDefaults.cardColors(containerColor = Color.White),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("6. Báo cáo từ xa miễn phí (Điện thoại Android & Laptop)", fontWeight = FontWeight.Bold)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Bật gửi báo cáo sử dụng từ xa", fontWeight = FontWeight.Medium)
                            Text(
                                text = "Tự động báo tin dạng chữ khi phát hiện người dùng, hết giờ khóa máy hoặc theo chu kỳ.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF546E7A)
                            )
                        }
                        Switch(
                            checked = remoteReportEnabled,
                            onCheckedChange = { enabled ->
                                remoteReportEnabled = enabled
                                scope.launch { container.settings.setRemoteReportEnabled(enabled) }
                            }
                        )
                    }

                    OutlinedTextField(
                        value = ntfyTopicInput,
                        onValueChange = { ntfyTopicInput = it },
                        label = { Text("Mã kênh ntfy.sh (Miễn phí, không cần tạo tài khoản)") },
                        placeholder = { Text("Ví dụ: asis-tcl-7a9b2c") },
                        supportingText = {
                            val cleanTopic = ntfyTopicInput.trim()
                                .removePrefix("https://ntfy.sh/")
                                .removePrefix("http://ntfy.sh/")
                                .trim('/')
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    if (cleanTopic.isNotEmpty()) {
                                        "Laptop: mở https://ntfy.sh/$cleanTopic • Điện thoại Android: cài app 'ntfy' rồi bấm + Subscribe '$cleanTopic'"
                                    } else {
                                        "Bấm 'Tạo mã ngẫu nhiên' rồi mở https://ntfy.sh/<mã> trên Laptop hoặc app 'ntfy' trên Android."
                                    }
                                )
                                if (cleanTopic.isNotEmpty() && cleanTopic.length < 16) {
                                    Text(
                                        text = "Cảnh báo bảo mật: Mã ngắn (< 16 ký tự) dễ bị người lạ dò topic công khai! Hãy bấm 'Tạo mã ngẫu nhiên'.",
                                        color = Color(0xFFC62828),
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = {
                                val chars = "abcdefghjkmnpqrstuvwxyz23456789"
                                val rng = SecureRandom()
                                val suffix = (1..18).map { chars[rng.nextInt(chars.length)] }.joinToString("")
                                ntfyTopicInput = "asis-$suffix"
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Tạo mã ngẫu nhiên")
                        }
                        OutlinedButton(
                            enabled = !isTestingReport,
                            onClick = {
                                scope.launch {
                                    isTestingReport = true
                                    remoteTestResult = "Đang gửi báo cáo thử…"
                                    persistSettings()
                                    val pollRes = container.remoteReportSender.pollTelegramCommands { cmd, _ ->
                                        "🤖 ASIS Trợ Lý đã nhận lệnh '$cmd' từ Cài đặt!"
                                    }
                                    pollRes.autoBoundChatId?.let { detected ->
                                        telegramChatIdInput = detected
                                    }
                                    val profile = container.profileResolver.currentProfile()
                                    val res = container.remoteReportSender.sendReport(
                                        eventTitle = "Kiểm tra kết nối báo cáo từ xa",
                                        memberName = profile.name,
                                        mode = profile.mode,
                                        currentApp = context.packageName,
                                        usedSecondsToday = container.settings.getUsedSecondsToday(),
                                        dailyLimitMin = dailyLimitMin,
                                        force = true
                                    )
                                    val autoNote = pollRes.autoBoundChatId?.let { "\nĐã tự nhận Telegram Chat ID: $it" } ?: ""
                                    val pollErr = pollRes.error?.let { "\nTelegram kiểm tra: $it" } ?: ""
                                    remoteTestResult = res.fold(
                                        onSuccess = { "Thành công: $it$autoNote$pollErr" },
                                        onFailure = { "Lỗi: ${it.message}$autoNote$pollErr" }
                                    )
                                    isTestingReport = false
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (isTestingReport) "Đang gửi…" else "Gửi báo cáo thử ngay")
                        }
                    }

                    MinuteSelectorRow(
                        label = "Chu kỳ gửi báo cáo định kỳ: $remoteReportIntervalMin phút",
                        options = listOf(15, 30, 60),
                        selected = remoteReportIntervalMin,
                        onSelect = { min ->
                            remoteReportIntervalMin = min
                            scope.launch { container.settings.setRemoteReportIntervalMin(min) }
                        }
                    )

                    Text(
                        text = "Tùy chọn Telegram Bot (nhắn /status, /lock, /add15, /say <lời nhắn> cho bot bất kỳ lúc nào):",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF546E7A)
                    )
                    OutlinedTextField(
                        value = telegramTokenInput,
                        onValueChange = { telegramTokenInput = it },
                        label = { Text("Telegram Bot Token (tùy chọn)") },
                        placeholder = { Text(savedTelegramHint ?: "Dán token từ @BotFather") },
                        supportingText = savedTelegramHint?.let { hint -> { Text(hint) } },
                        singleLine = true,
                        visualTransformation = if (showTelegramToken) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            TextButton(onClick = { showTelegramToken = !showTelegramToken }) {
                                Text(if (showTelegramToken) "Ẩn" else "Hiện")
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = telegramChatIdInput,
                        onValueChange = { telegramChatIdInput = it },
                        label = { Text("Telegram Chat ID (tùy chọn)") },
                        placeholder = { Text("Ví dụ: 123456789") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (remoteTestResult != null) {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color(0xFFF5F5F5)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = remoteTestResult!!,
                                modifier = Modifier.padding(12.dp),
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
            }

            UpdateSectionCard(title = "7. Cập nhật 1 chạm & Cấu hình từ xa (GitHub)")

            Button(
                onClick = {
                    scope.launch {
                        persistSettings()
                        Toast.makeText(context, "Đã lưu tất cả cài đặt", Toast.LENGTH_SHORT).show()
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF6C00)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Lưu tất cả cài đặt")
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun MinuteSelectorRow(
    label: String,
    options: List<Int>,
    selected: Int,
    onSelect: (Int) -> Unit
) {
    Column {
        Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            options.forEach { m ->
                FilterChip(
                    selected = selected == m,
                    onClick = { onSelect(m) },
                    label = { Text(if (m == 1) "1p (Test)" else "${m}p") }
                )
            }
        }
    }
}

@Composable
private fun AppPickerDialog(
    onDismiss: () -> Unit,
    onSaved: (Int) -> Unit
) {
    val context = LocalContext.current
    val container = remember { context.appContainer }
    val scope = rememberCoroutineScope()

    var apps by remember { mutableStateOf<List<InstalledAppInfo>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    val checkedMap = remember { mutableStateMapOf<String, Boolean>() }
    val forbiddenMap = remember { mutableStateMapOf<String, Boolean>() }

    LaunchedEffect(Unit) {
        val loaded = InstalledAppsLoader.loadLaunchableApps(context)
        val savedRules = container.appRuleDao.getControlledRules().associateBy { it.packageName }
        loaded.forEach { app ->
            val rule = savedRules[app.packageName]
            checkedMap[app.packageName] = rule != null
            forbiddenMap[app.packageName] = rule?.dailyLimitMin == AsisAppBlockerService.RULE_FORBIDDEN
        }
        apps = loaded
        loading = false
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Chọn ứng dụng kiểm soát") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        apps.forEach { app ->
                            if (app.isSuggestedEntertainment) checkedMap[app.packageName] = true
                        }
                    }) {
                        Text("Chọn app giải trí")
                    }
                    TextButton(onClick = {
                        apps.forEach {
                            checkedMap[it.packageName] = false
                            forbiddenMap[it.packageName] = false
                        }
                    }) {
                        Text("Bỏ chọn hết")
                    }
                }
                if (loading) {
                    Text("Đang tải danh sách ứng dụng…", modifier = Modifier.padding(16.dp), textAlign = TextAlign.Center)
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                        items(apps, key = { it.packageName }) { app ->
                            val isChecked = checkedMap[app.packageName] == true
                            val isForbidden = forbiddenMap[app.packageName] == true
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { checkedMap[app.packageName] = !isChecked }
                                    .padding(vertical = 4.dp)
                            ) {
                                Checkbox(
                                    checked = isChecked,
                                    onCheckedChange = { checkedMap[app.packageName] = it }
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(app.label, fontWeight = FontWeight.Medium)
                                    Text(app.packageName, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                                }
                                if (isChecked) {
                                    FilterChip(
                                        selected = isForbidden,
                                        onClick = { forbiddenMap[app.packageName] = !isForbidden },
                                        label = {
                                            Text(
                                                text = if (isForbidden) "Cấm mở" else "Tính giờ",
                                                color = if (isForbidden) Color(0xFFC62828) else Color(0xFF1565C0)
                                            )
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    scope.launch {
                        val entities = apps.map { app ->
                            val controlled = checkedMap[app.packageName] == true
                            val forbidden = controlled && forbiddenMap[app.packageName] == true
                            AppRuleEntity(
                                packageName = app.packageName,
                                appLabel = app.label,
                                controlled = controlled,
                                dailyLimitMin = if (forbidden) AsisAppBlockerService.RULE_FORBIDDEN else 0
                            )
                        }
                        container.appRuleDao.clearAll()
                        container.appRuleDao.upsertAll(entities)
                        onSaved(entities.count { it.controlled })
                    }
                }
            ) {
                Text("Lưu danh sách")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Hủy")
            }
        }
    )
}
