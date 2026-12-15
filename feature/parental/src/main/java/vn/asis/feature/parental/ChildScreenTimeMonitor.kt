package vn.asis.feature.parental

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import vn.asis.core.common.AppMode
import vn.asis.core.common.AsisLog
import vn.asis.core.data.AppRuleDao
import vn.asis.core.data.SettingsRepository
import vn.asis.core.data.UsageSessionDao
import java.time.LocalDate

class ChildScreenTimeMonitor(
    private val context: Context,
    private val settings: SettingsRepository,
    private val appRuleDao: AppRuleDao,
    private val lockOverlay: LockOverlayController,
    private val scope: CoroutineScope,
    private val usageSessionDao: UsageSessionDao? = null,
    private val memberIdProvider: suspend () -> Long = { 0L },
    private val modeProvider: suspend () -> AppMode = { settings.testMode.first() },
    private val dailyLimitMinProvider: suspend () -> Int = { settings.dailyLimitMinutes.first() },
    private val onUsageReport: (suspend (eventTitle: String, currentApp: String?) -> Unit)? = null,
    private val onBlinkReminder: () -> Unit
) {
    private val usageStatsManager = context.getSystemService(UsageStatsManager::class.java)
    private val powerManager = context.getSystemService(PowerManager::class.java)
    private val appLabelCache = HashMap<String, String>()

    private var monitorJob: Job? = null
    private var continuousScreenSeconds = 0
    private var periodicReportElapsedSec = 0
    @Volatile
    private var lastForegroundPackage: String? = null
    private var lastEventQueryTime = 0L

    fun currentForegroundPackage(): String? = lastForegroundPackage

    fun start() {
        if (monitorJob?.isActive == true) return
        lastEventQueryTime = System.currentTimeMillis() - 60_000L
        monitorJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(POLL_INTERVAL_MS)
                try {
                    tick()
                } catch (t: Throwable) {
                    AsisLog.w("ChildScreenTimeMonitor tick error", t)
                }
            }
        }
        AsisLog.i("ChildScreenTimeMonitor started")
    }

    fun stop() {
        monitorJob?.cancel()
        monitorJob = null
        lockOverlay.dismiss()
    }

    fun triggerTestBlinkReminder() {
        continuousScreenSeconds = 0
        onBlinkReminder()
    }

    fun triggerTestLock() {
        scope.launch(Dispatchers.IO) {
            val breakMin = settings.breakDurationMinutes.first()
            lockOverlay.show(breakMin * 60, manual = true)
        }
    }

    private suspend fun tick() {
        val interactive = powerManager?.isInteractive ?: true
        if (!interactive) {
            continuousScreenSeconds = 0
            return
        }

        val hasUsagePerm = UsagePermissionHelper.hasUsageStatsPermission(context)
        val fgPkg = if (hasUsagePerm) detectForegroundPackage() else null

        if (hasUsagePerm && fgPkg != null && fgPkg != context.packageName && fgPkg != "com.android.systemui") {
            val today = LocalDate.now().toEpochDay()
            val memberId = memberIdProvider()
            usageSessionDao?.recordUsage(
                day = today,
                memberId = memberId,
                pkg = fgPkg,
                label = resolveAppLabel(fgPkg),
                deltaSec = POLL_INTERVAL_SEC
            )
        }

        if (settings.remoteReportEnabled.first()) {
            val reportIntervalSec = settings.remoteReportIntervalMin.first() * 60
            periodicReportElapsedSec += POLL_INTERVAL_SEC
            if (periodicReportElapsedSec >= reportIntervalSec) {
                periodicReportElapsedSec = 0
                onUsageReport?.invoke("Báo cáo định kỳ tình hình sử dụng", fgPkg ?: lastForegroundPackage)
            }
        } else {
            periodicReportElapsedSec = 0
        }

        val mode = modeProvider()
        if (mode != AppMode.CHILD) {
            continuousScreenSeconds = 0
            if (lockOverlay.isLocked.value && !lockOverlay.isManualLock.value) {
                lockOverlay.dismiss()
            }
            return
        }

        if (lockOverlay.isLocked.value) {
            return
        }

        val blinkLimitSec = settings.blinkReminderMinutes.first() * 60
        continuousScreenSeconds += POLL_INTERVAL_SEC
        if (continuousScreenSeconds >= blinkLimitSec) {
            continuousScreenSeconds = 0
            onBlinkReminder()
        }

        if (!hasUsagePerm || fgPkg == null) {
            return
        }

        val rule = appRuleDao.getRule(fgPkg)
        if (rule != null && rule.controlled) {
            if (rule.dailyLimitMin == -1) {
                val breakMin = settings.breakDurationMinutes.first()
                AsisLog.i("Forbidden app detected in CHILD mode ($fgPkg), locking for ${breakMin}m")
                lockOverlay.show(breakMin * 60)
                onUsageReport?.invoke("Phát hiện mở app bị cấm (${rule.appLabel}) — Đã khóa", fgPkg)
                return
            }
            val totalUsedSec = settings.addUsedSecondsToday(POLL_INTERVAL_SEC)
            val dailyLimitSec = dailyLimitMinProvider() * 60
            if (totalUsedSec >= dailyLimitSec) {
                val breakMin = settings.breakDurationMinutes.first()
                AsisLog.i("Daily limit reached ($totalUsedSec/$dailyLimitSec s on $fgPkg), locking for ${breakMin}m")
                lockOverlay.show(breakMin * 60)
                onUsageReport?.invoke("Hết giờ chơi — Đã khóa màn hình tạm thời", fgPkg)
            }
        }
    }

    private fun resolveAppLabel(packageName: String): String {
        appLabelCache[packageName]?.let { return it }
        val label = runCatching {
            val pm = context.packageManager
            val info = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(info).toString()
        }.getOrDefault(packageName)
        appLabelCache[packageName] = label
        return label
    }

    private fun detectForegroundPackage(): String? {
        val manager = usageStatsManager ?: return lastForegroundPackage
        val now = System.currentTimeMillis()
        val start = (lastEventQueryTime - 2_000L).coerceAtLeast(now - 120_000L)
        val events = manager.queryEvents(start, now)
        val event = UsageEvents.Event()
        var latestResumed: String? = null
        var latestTs = 0L

        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED && event.timeStamp >= latestTs) {
                latestTs = event.timeStamp
                latestResumed = event.packageName
            }
        }
        lastEventQueryTime = now

        if (latestResumed != null) {
            lastForegroundPackage = latestResumed
            return lastForegroundPackage
        }

        if (lastForegroundPackage == null) {
            val stats = manager.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, now - 7_200_000L, now)
            val recent = stats?.maxByOrNull { it.lastTimeUsed }
            if (recent != null && recent.lastTimeUsed > 0L) {
                lastForegroundPackage = recent.packageName
            }
        }
        return lastForegroundPackage
    }

    companion object {
        private const val POLL_INTERVAL_SEC = 5
        private const val POLL_INTERVAL_MS = POLL_INTERVAL_SEC * 1000L
    }
}
