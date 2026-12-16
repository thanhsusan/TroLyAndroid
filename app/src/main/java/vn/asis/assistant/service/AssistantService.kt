package vn.asis.assistant.service

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import vn.asis.assistant.ActivateActivity
import vn.asis.assistant.AsisApplication
import vn.asis.assistant.MainActivity
import vn.asis.assistant.R
import vn.asis.assistant.SettingsActivity
import vn.asis.assistant.appContainer
import vn.asis.assistant.brain.AssistantToolExecutor
import vn.asis.assistant.coordinator.AssistantCoordinator
import vn.asis.assistant.overlay.BubbleOverlayController
import vn.asis.core.common.AppMode
import vn.asis.core.common.AsisLog
import vn.asis.core.data.SecretStore
import vn.asis.feature.face.FaceScanScheduler
import vn.asis.feature.face.SingleFrameCamera
import vn.asis.feature.parental.ChildScreenTimeMonitor
import vn.asis.feature.parental.LockOverlayController
import java.time.LocalDate

class AssistantService : LifecycleService() {

    private lateinit var controller: BubbleOverlayController
    private lateinit var coordinator: AssistantCoordinator
    private lateinit var lockOverlay: LockOverlayController
    private lateinit var screenTimeMonitor: ChildScreenTimeMonitor
    private lateinit var singleFrameCamera: SingleFrameCamera
    private lateinit var faceScanScheduler: FaceScanScheduler
    private var telegramPollJob: Job? = null
    private var remoteSyncJob: Job? = null
    private val reminderJobs = mutableListOf<Job>()
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var micReady: Boolean = false

    @Volatile
    private var startedForeground: Boolean = false

    @Volatile
    private var assistantEnabledCached: Boolean = true

    @Volatile
    private var hideStopInNotif: Boolean = false

    private var currentNotifText: String = ""

    override fun onCreate() {
        super.onCreate()
        _isRunning.value = true
        currentNotifText = getString(R.string.notif_ready)

        val container = appContainer
        singleFrameCamera = SingleFrameCamera(this)

        controller = BubbleOverlayController(
            context = this,
            settings = container.settings,
            scope = lifecycleScope,
            onTap = { coordinator.onBubbleTap() },
            onCameraAsk = { triggerCameraAsk() },
            onOpenSettings = {
                val intent = Intent(this, SettingsActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(intent)
            },
            onStopAssistant = {
                startService(intent(this, ACTION_STOP))
            }
        )

        val toolExecutor = AssistantToolExecutor(
            container = container,
            onScheduleReminder = { minutes, note ->
                scheduleVoiceReminder(minutes, note)
            }
        )

        coordinator = AssistantCoordinator(
            container = container,
            controller = controller,
            scope = lifecycleScope,
            toolExecutor = toolExecutor,
            isMicReady = { micReady && hasRecordAudioPermission() },
            requestActivation = {
                val actIntent = Intent(this, ActivateActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(actIntent)
            },
            onNotificationTextChanged = { text ->
                updateNotification(text)
            }
        )

        lockOverlay = LockOverlayController(
            context = this,
            secretStore = container.secretStore,
            scope = lifecycleScope,
            onParentUnlocked = {
                container.settings.grantExtraMinutesToday(15)
                AsisLog.i("LockOverlay unlocked by parent (+15m)")
            }
        )

        screenTimeMonitor = ChildScreenTimeMonitor(
            context = this,
            settings = container.settings,
            appRuleDao = container.appRuleDao,
            lockOverlay = lockOverlay,
            scope = lifecycleScope,
            usageSessionDao = container.usageSessionDao,
            memberIdProvider = { container.profileResolver.currentProfile().id },
            modeProvider = { container.profileResolver.currentProfile().mode },
            dailyLimitMinProvider = { container.effectiveDailyLimitMinutes() },
            onUsageReport = { eventTitle, currentApp ->
                val profile = container.profileResolver.currentProfile()
                container.remoteReportSender.sendReport(
                    eventTitle = eventTitle,
                    memberName = profile.name,
                    mode = profile.mode,
                    currentApp = currentApp,
                    usedSecondsToday = container.settings.getUsedSecondsToday(),
                    dailyLimitMin = container.effectiveDailyLimitMinutes()
                )
            },
            onBlinkReminder = {
                lifecycleScope.launch {
                    coordinator.remindBlink()
                }
            }
        )
        screenTimeMonitor.start()

        lifecycleScope.launch(Dispatchers.IO) {
            val hasFptKey = !container.secretStore.get(SecretStore.FPT_API_KEY).isNullOrBlank()
            container.settings.migrateDefaultTtsOfflineOnce(hasFptApiKey = hasFptKey)
        }

        val cm = getSystemService(ConnectivityManager::class.java)
        if (cm != null) {
            connectivityManager = cm
            val cb = object : ConnectivityManager.NetworkCallback() {
                @Volatile
                private var lastNetwork: Network? = null

                @Volatile
                private var lastSignature: Int = 0

                private fun capabilitiesSignature(caps: NetworkCapabilities): Int {
                    var sig = 0
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) sig = sig or 1
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) sig = sig or 2
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) sig = sig or 4
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) sig = sig or 8
                    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) sig = sig or 16
                    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) sig = sig or 32
                    return sig
                }

                override fun onAvailable(network: Network) {
                    if (network != lastNetwork) {
                        lastNetwork = network
                        AsisLog.d("Network available; evicting stale HTTP connections")
                        appContainer.onNetworkChanged()
                    }
                }

                override fun onLost(network: Network) {
                    if (network == lastNetwork) {
                        lastNetwork = null
                        lastSignature = 0
                        AsisLog.d("Active network lost; evicting stale HTTP connections")
                        appContainer.onNetworkChanged()
                    }
                }

                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    val sig = capabilitiesSignature(networkCapabilities)
                    if (network != lastNetwork || sig != lastSignature) {
                        lastNetwork = network
                        lastSignature = sig
                        appContainer.onNetworkChanged()
                    }
                }
            }
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            runCatching {
                cm.registerNetworkCallback(req, cb)
                networkCallback = cb
            }.onFailure {
                AsisLog.w("Failed to register NetworkCallback", it)
            }
        }

        faceScanScheduler = FaceScanScheduler(
            context = this,
            owner = this,
            scope = lifecycleScope,
            settings = container.settings,
            memberDao = container.memberDao,
            embeddingDao = container.faceEmbeddingDao,
            pendingFaceDao = container.pendingFaceDao,
            pipeline = container.facePipeline,
            matcher = container.faceMatcher,
            camera = singleFrameCamera,
            tracker = container.presenceTracker,
            isAssistantBusy = { coordinator.isBusy },
            onMemberChanged = { _ ->
                lifecycleScope.launch {
                    val profile = container.profileResolver.currentProfile()
                    refreshChildNotifState(profile.mode)
                    if (profile.id > 0L) {
                        coordinator.greet(profile)
                        val fgApp = if (::screenTimeMonitor.isInitialized) {
                            screenTimeMonitor.currentForegroundPackage()
                        } else {
                            null
                        }
                        container.remoteReportSender.sendReport(
                            eventTitle = "Phát hiện thành viên đang dùng máy: ${profile.name}",
                            memberName = profile.name,
                            mode = profile.mode,
                            currentApp = fgApp,
                            usedSecondsToday = container.settings.getUsedSecondsToday(),
                            dailyLimitMin = container.effectiveDailyLimitMinutes()
                        )
                    }
                }
            }
        )
        faceScanScheduler.start()
        startRemoteConfigSync()
        startTelegramCommandPolling()
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                val cutoff = LocalDate.now().toEpochDay() - 90L
                container.usageSessionDao.deleteOlderThan(cutoff)
                container.chatDao.trim(500)
            }.onFailure {
                AsisLog.w("SQLite maintenance failed", it)
            }
        }
        lifecycleScope.launch {
            refreshChildNotifState(container.profileResolver.currentProfile().mode)
        }

        AsisLog.i("AssistantService created")
    }

    private fun refreshChildNotifState(mode: AppMode) {
        val nextHide = mode == AppMode.CHILD
        if (hideStopInNotif != nextHide) {
            hideStopInNotif = nextHide
            updateNotification(currentNotifText)
        }
    }

    private fun triggerCameraAsk() {
        if (!hasCameraPermission()) {
            controller.showText("Cần cấp quyền Camera trong màn hình chính để dùng Hỏi qua Camera!", 5000L)
            return
        }
        coordinator.startCameraQuestion {
            singleFrameCamera.capture(this, timeoutMs = 4500L, useBackCamera = true)
        }
    }

    private fun scheduleVoiceReminder(minutes: Int, note: String) {
        val job = lifecycleScope.launch {
            delay(minutes * 60_000L)
            if (Settings.canDrawOverlays(this@AssistantService)) {
                controller.show()
                coordinator.remindScheduled(note)
            }
        }
        reminderJobs.add(job)
        job.invokeOnCompletion { reminderJobs.remove(job) }
    }

    private fun startRemoteConfigSync() {
        remoteSyncJob?.cancel()
        remoteSyncJob = lifecycleScope.launch(Dispatchers.IO) {
            delay(3_000L)
            while (isActive) {
                try {
                    if (appContainer.isNetworkAvailable()) {
                        appContainer.remoteConfigManager.syncNow()
                    }
                } catch (t: Throwable) {
                    AsisLog.w("Periodic remote config sync failed", t)
                }
                delay(6 * 60 * 60 * 1000L)
            }
        }
    }

    private fun startTelegramCommandPolling() {
        telegramPollJob?.cancel()
        telegramPollJob = lifecycleScope.launch(Dispatchers.IO) {
            delay(2_000L)
            var welcomed = false
            var backoffMs = 15_000L
            while (isActive) {
                val token = appContainer.secretStore.get(SecretStore.TELEGRAM_BOT_TOKEN)?.trim().orEmpty()
                if (token.isEmpty()) {
                    delay(30_000L)
                    continue
                }
                if (!appContainer.isNetworkAvailable()) {
                    delay(15_000L)
                    continue
                }
                if (!welcomed) {
                    runCatching { trySendTelegramWelcomeOnce() }
                    welcomed = true
                }
                var hadError = false
                try {
                    val res = appContainer.remoteReportSender.pollTelegramCommands { cmd, arg ->
                        handleTelegramCommand(cmd, arg)
                    }
                    if (res.error != null) {
                        AsisLog.d("Telegram poll note: ${res.error}")
                        hadError = true
                    }
                } catch (t: Throwable) {
                    AsisLog.w("Telegram command loop error", t)
                    hadError = true
                }
                if (hadError) {
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2L).coerceAtMost(120_000L)
                } else {
                    backoffMs = 15_000L
                    delay(10_000L)
                }
            }
        }
    }

    private suspend fun trySendTelegramWelcomeOnce() {
        val container = appContainer
        val token = container.secretStore.get(SecretStore.TELEGRAM_BOT_TOKEN)?.trim().orEmpty()
        val chatId = container.settings.telegramChatId.first().trim()
        if (token.isEmpty() || chatId.isEmpty()) return

        val sentVer = container.settings.telegramWelcomeVersion.first()
        if (sentVer >= TELEGRAM_WELCOME_VERSION) return

        val msg = "🤖 ASIS Trợ Lý trên máy TCL đã kết nối Telegram thành công!\n\n" +
            buildTelegramStatusText() + "\n\n" +
            TELEGRAM_HELP_FOOTER
        val ok = container.remoteReportSender.sendTelegramReply(msg, overrideChatId = chatId)
        AsisLog.i("Telegram startup hello chatId=$chatId ok=$ok")
        if (ok) {
            container.settings.setTelegramWelcomeVersion(TELEGRAM_WELCOME_VERSION)
        }
    }

    private suspend fun buildTelegramStatusText(): String {
        val container = appContainer
        val profile = container.profileResolver.currentProfile()
        val usedSec = container.settings.getUsedSecondsToday()
        val limitMin = container.effectiveDailyLimitMinutes()
        val currentApp = if (::screenTimeMonitor.isInitialized) {
            screenTimeMonitor.currentForegroundPackage()
        } else {
            null
        }
        val modeStr = when (profile.mode) {
            AppMode.CHILD -> "Trẻ em"
            AppMode.ADULT -> "Người lớn"
            AppMode.GUEST -> "Khách"
        }
        val lockedStr = if (::lockOverlay.isInitialized && lockOverlay.isLocked.value) "Đang khóa" else "Đang mở"
        val blockerStr = if (AsisAppBlockerService.isServiceEnabled(this)) "Đã bật" else "Chưa bật"
        val rc = container.remoteConfigManager.config.value
        val appVer = container.appUpdateManager.getCurrentVersionName()
        return "Trạng thái máy TCL (ASIS v$appVer):\n" +
            "• Người dùng: ${profile.name} ($modeStr)\n" +
            "• Ứng dụng: ${currentApp ?: "Màn hình chính"}\n" +
            "• Đã dùng hôm nay: ${usedSec / 60} phút ${usedSec % 60} giây / $limitMin phút\n" +
            "• Màn hình khóa: $lockedStr\n" +
            "• Chặn app Trợ năng: $blockerStr\n" +
            "• Cấu hình từ xa: v${rc.configVersion}"
    }

    private suspend fun handleTelegramCommand(cmd: String, arg: String): String {
        val container = appContainer
        return when (cmd) {
            "status" -> buildTelegramStatusText()
            "lock" -> {
                if (Settings.canDrawOverlays(this) && ::screenTimeMonitor.isInitialized) {
                    screenTimeMonitor.triggerTestLock()
                    "Đã khóa màn hình nghỉ ngơi trên máy TCL."
                } else {
                    "Không thể khóa màn hình vì chưa cấp quyền Overlay."
                }
            }
            "unlock" -> {
                if (::lockOverlay.isInitialized) {
                    lockOverlay.dismiss()
                }
                "Đã mở khóa màn hình trên máy TCL."
            }
            "add15" -> {
                container.settings.grantExtraMinutesToday(15)
                if (::lockOverlay.isInitialized) {
                    lockOverlay.dismiss()
                }
                "Đã cộng thêm 15 phút chơi hôm nay và mở khóa màn hình."
            }
            "say" -> {
                if (arg.isBlank()) {
                    "Hãy nhập nội dung sau lệnh, ví dụ: /say Con nghỉ mắt 5 phút nhé"
                } else {
                    lifecycleScope.launch {
                        controller.show()
                        coordinator.speakCustomMessage(arg)
                    }
                    "Đã phát lời nhắn tới máy TCL: \"$arg\""
                }
            }
            "sync" -> {
                when (val res = container.remoteConfigManager.syncNow()) {
                    is vn.asis.assistant.update.RemoteSyncResult.Success ->
                        "☁ Đã đồng bộ cấu hình từ xa v${res.config.configVersion} (Model: ${res.config.recommendedGeminiModel}, chặn thêm: ${res.config.remoteBlockedPackages.size} app)."
                    is vn.asis.assistant.update.RemoteSyncResult.Error ->
                        "Lỗi đồng bộ cấu hình từ xa: ${res.message}"
                }
            }
            "version" -> {
                val curName = container.appUpdateManager.getCurrentVersionName()
                val curCode = container.appUpdateManager.getCurrentVersionCode()
                when (val upd = container.appUpdateManager.checkForUpdate()) {
                    is vn.asis.assistant.update.UpdateCheckResult.UpdateAvailable ->
                        "🚀 Đang cài: v$curName (Build $curCode).\nCó bản mới trên GitHub: v${upd.info.versionName} (Build ${upd.info.versionCode}).\nGhi chú: ${upd.info.releaseNotes}\nHãy mở app trên máy TCL và bấm 'Cập nhật ngay (1 chạm)'."
                    is vn.asis.assistant.update.UpdateCheckResult.UpToDate ->
                        "✅ Đang dùng phiên bản mới nhất: v$curName (Build $curCode)."
                    is vn.asis.assistant.update.UpdateCheckResult.Error ->
                        "Đang dùng v$curName (Build $curCode). Lỗi kiểm tra GitHub: ${upd.message}"
                }
            }
            else -> {
                "🤖 ASIS Trợ Lý đang sẵn sàng!\n\n" +
                    buildTelegramStatusText() + "\n\n" +
                    TELEGRAM_HELP_FOOTER
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val action = intent?.action ?: ACTION_START_BOOT
        AsisLog.i("AssistantService onStartCommand action=$action")

        if (action == ACTION_STOP) {
            val pinVerified = intent?.getBooleanExtra(EXTRA_PIN_VERIFIED, false) == true
            if (pinVerified) {
                stopAssistantCompletely()
            } else {
                lifecycleScope.launch {
                    val mode = appContainer.profileResolver.currentProfile().mode
                    if (mode == AppMode.CHILD) {
                        AsisLog.i("Blocked ACTION_STOP in CHILD mode without Parent PIN")
                        controller.show()
                        controller.showText("Cần mã PIN Phụ huynh trong app để tắt trợ lý!", 5000L)
                    } else {
                        stopAssistantCompletely()
                    }
                }
            }
            return START_STICKY
        }

        if (!Settings.canDrawOverlays(this)) {
            AsisLog.w("Missing SYSTEM_ALERT_WINDOW, stopping AssistantService")
            goForeground(withMic = false)
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        when (action) {
            ACTION_START, ACTION_UPGRADE, ACTION_START_BOOT -> {
                assistantEnabledCached = true
                goForeground(withMic = true)
                controller.show()
                if (micReady) {
                    coordinator.markMicReady()
                } else {
                    coordinator.setInactiveMode()
                }
            }
            ACTION_LISTEN -> {
                if (!startedForeground) goForeground(withMic = true)
                controller.show()
                coordinator.onBubbleTap()
            }
            ACTION_TOGGLE_BUBBLE -> {
                if (!startedForeground) goForeground(withMic = false)
                controller.toggle()
            }
            ACTION_TEST_BLINK -> {
                if (!startedForeground) goForeground(withMic = false)
                controller.show()
                screenTimeMonitor.triggerTestBlinkReminder()
            }
            ACTION_TEST_LOCK -> {
                if (!startedForeground) goForeground(withMic = false)
                screenTimeMonitor.triggerTestLock()
            }
            ACTION_SCAN_FACE -> {
                if (!startedForeground) goForeground(withMic = true)
                controller.show()
                lifecycleScope.launch {
                    faceScanScheduler.scanNow("manual", force = true)
                }
            }
            ACTION_APP_BLOCKED_REMINDER -> {
                if (!startedForeground) goForeground(withMic = false)
                controller.show()
                val label = intent?.getStringExtra(EXTRA_APP_LABEL)?.takeIf { it.isNotBlank() } ?: "này"
                lifecycleScope.launch {
                    coordinator.remindAppBlocked(label)
                }
            }
        }

        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::controller.isInitialized) {
            controller.onConfigurationChanged()
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (!assistantEnabledCached || !Settings.canDrawOverlays(this)) return
        try {
            val restartIntent = intent(this, ACTION_START)
            val pi = PendingIntent.getForegroundService(
                this,
                2001,
                restartIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val am = getSystemService(AlarmManager::class.java)
            am?.set(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + 1000L,
                pi
            )
            AsisLog.i("onTaskRemoved scheduled AssistantService recovery alarm")
        } catch (t: Throwable) {
            AsisLog.w("onTaskRemoved schedule recovery failed", t)
        }
    }

    override fun onDestroy() {
        _isRunning.value = false
        remoteSyncJob?.cancel()
        telegramPollJob?.cancel()
        networkCallback?.let { cb ->
            runCatching { connectivityManager?.unregisterNetworkCallback(cb) }
        }
        networkCallback = null
        if (::faceScanScheduler.isInitialized) faceScanScheduler.stop()
        if (::screenTimeMonitor.isInitialized) screenTimeMonitor.stop()
        if (::lockOverlay.isInitialized) lockOverlay.dismiss()
        if (::coordinator.isInitialized) coordinator.destroy()
        if (::controller.isInitialized) controller.destroy()
        AsisLog.i("AssistantService destroyed")
        super.onDestroy()
    }

    private fun goForeground(withMic: Boolean) {
        val specialType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        val micType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            0
        }
        val cameraType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        } else {
            0
        }

        val canUseMic = withMic && hasRecordAudioPermission()
        val canUseCamera = canUseMic && hasCameraPermission()
        val requestedType = when {
            canUseCamera -> specialType or micType or cameraType
            canUseMic -> specialType or micType
            else -> specialType
        }

        try {
            val text = if (canUseMic) getString(R.string.notif_ready) else getString(R.string.notif_inactive)
            currentNotifText = text
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(text), requestedType)
            startedForeground = true
            micReady = canUseMic
            AsisLog.i("Foreground started with micReady=$micReady type=$requestedType")
        } catch (t: Throwable) {
            AsisLog.w("startForeground(type=$requestedType) rejected", t)
            if (canUseCamera) {
                try {
                    val text = getString(R.string.notif_ready)
                    currentNotifText = text
                    val micSpecial = specialType or micType
                    ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(text), micSpecial)
                    startedForeground = true
                    micReady = true
                    AsisLog.i("Foreground fallback started with micReady=true type=$micSpecial")
                    return
                } catch (micErr: Throwable) {
                    AsisLog.w("startForeground(mic+special) rejected, falling back to specialUse", micErr)
                }
            }
            micReady = false
            val text = getString(R.string.notif_inactive)
            currentNotifText = text
            try {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(text), specialType)
                startedForeground = true
            } catch (inner: Throwable) {
                AsisLog.e("Fallback startForeground also failed", inner)
            }
        }
    }

    private fun stopAssistantCompletely() {
        assistantEnabledCached = false
        lifecycleScope.launch {
            appContainer.settings.setAssistantEnabled(false)
        }
        if (startedForeground) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
        stopSelf()
    }

    private fun updateNotification(text: String) {
        currentNotifText = text
        if (!startedForeground) return
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(NOTIFICATION_ID, buildNotification(text))
        } catch (t: Throwable) {
            AsisLog.w("Failed to update notification", t)
        }
    }

    private fun buildNotification(contentText: String): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            100,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val listenIntent = PendingIntent.getService(
            this,
            101,
            intent(this, ACTION_LISTEN),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val toggleIntent = PendingIntent.getService(
            this,
            102,
            intent(this, ACTION_TOGGLE_BUBBLE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            103,
            intent(this, ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = NotificationCompat.Builder(this, AsisApplication.SERVICE_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_asis)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(contentText)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, "Nói", listenIntent)
            .addAction(0, "Ẩn/Hiện", toggleIntent)
        if (!hideStopInNotif) {
            builder.addAction(0, "Tắt", stopIntent)
        }
        return builder.build()
    }

    private fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun hasCameraPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
    }

    companion object {
        const val ACTION_START = "vn.asis.assistant.action.START"
        const val ACTION_START_BOOT = "vn.asis.assistant.action.START_BOOT"
        const val ACTION_UPGRADE = "vn.asis.assistant.action.UPGRADE"
        const val ACTION_STOP = "vn.asis.assistant.action.STOP"
        const val ACTION_LISTEN = "vn.asis.assistant.action.LISTEN"
        const val ACTION_TOGGLE_BUBBLE = "vn.asis.assistant.action.TOGGLE_BUBBLE"
        const val ACTION_TEST_BLINK = "vn.asis.assistant.action.TEST_BLINK"
        const val ACTION_TEST_LOCK = "vn.asis.assistant.action.TEST_LOCK"
        const val ACTION_SCAN_FACE = "vn.asis.assistant.action.SCAN_FACE"
        const val ACTION_APP_BLOCKED_REMINDER = "vn.asis.assistant.action.APP_BLOCKED_REMINDER"
        const val EXTRA_APP_LABEL = "extra_app_label"
        const val EXTRA_PIN_VERIFIED = "extra_pin_verified"

        private const val NOTIFICATION_ID = 1001
        private const val TELEGRAM_WELCOME_VERSION = 2
        private const val TELEGRAM_HELP_FOOTER =
            "Các lệnh điều khiển từ xa ASIS:\n" +
                "• /status — Xem ai đang dùng, đang mở app gì, số phút đã chơi\n" +
                "• /lock — Khóa màn hình nghỉ ngơi ngay lập tức\n" +
                "• /unlock — Mở khóa màn hình ngay lập tức\n" +
                "• /add15 — Cộng thêm 15 phút và mở khóa\n" +
                "• /say <nội dung> — Nhắn giọng nói cho bé nghe ngay\n" +
                "• /sync — Đồng bộ cấu hình từ xa GitHub ngay\n" +
                "• /version — Kiểm tra phiên bản app & bản cập nhật mới"

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        fun intent(context: Context, action: String): Intent {
            return Intent(context, AssistantService::class.java).setAction(action)
        }
    }
}
