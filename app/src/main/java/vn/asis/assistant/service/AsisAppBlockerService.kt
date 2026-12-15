package vn.asis.assistant.service

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import vn.asis.assistant.appContainer
import vn.asis.core.common.AppMode
import vn.asis.core.common.AsisLog

class AsisAppBlockerService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var lastRemindAtMs: Long = 0L

    @Volatile
    private var lastBlockedLockAtMs: Long = 0L

    @Volatile
    private var lastHandledPkg: String = ""

    @Volatile
    private var lastHandledAtMs: Long = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString()?.trim().orEmpty()
        if (pkg.isEmpty()) return

        val eventNow = System.currentTimeMillis()
        if (pkg == lastHandledPkg && eventNow - lastHandledAtMs < EVENT_DEBOUNCE_MS) {
            return
        }
        lastHandledPkg = pkg
        lastHandledAtMs = eventNow

        serviceScope.launch {
            try {
                val container = appContainer
                if (!AssistantService.isRunning.value && Settings.canDrawOverlays(this@AsisAppBlockerService)) {
                    if (container.settings.assistantEnabled.first()) {
                        AsisLog.i("AsisAppBlockerService reviving stopped AssistantService")
                        ContextCompat.startForegroundService(
                            this@AsisAppBlockerService,
                            AssistantService.intent(this@AsisAppBlockerService, AssistantService.ACTION_START)
                        )
                    }
                }

                if (pkg == packageName || pkg in IGNORED_PACKAGES) return@launch
                val profile = container.profileResolver.currentProfile()
                if (profile.mode != AppMode.CHILD) return@launch

                val now = System.currentTimeMillis()
                if (pkg in PROTECTED_SETTINGS_PACKAGES) {
                    val blockSettings = container.settings.blockSystemSettingsInChildMode.first()
                    if (blockSettings && now > allowSystemSettingsUntilMs) {
                        withContext(Dispatchers.Main) {
                            performGlobalAction(GLOBAL_ACTION_HOME)
                        }
                        AsisLog.i("AsisAppBlockerService blocked protected system package=$pkg in CHILD mode")
                        if (now - lastRemindAtMs >= REMIND_COOLDOWN_MS) {
                            lastRemindAtMs = now
                            triggerReminder("Cài đặt hệ thống")
                        }
                        return@launch
                    }
                    return@launch
                }

                if (!container.settings.instantAppBlockEnabled.first()) return@launch

                val rc = container.remoteConfigManager.config.value
                val isRemotelyBlocked = pkg in rc.remoteBlockedPackages
                val rule = container.appRuleDao.getRule(pkg)

                if (isRemotelyBlocked || (rule != null && rule.controlled && rule.dailyLimitMin == RULE_FORBIDDEN)) {
                    withContext(Dispatchers.Main) {
                        performGlobalAction(GLOBAL_ACTION_HOME)
                    }
                    val blockedLabel = rule?.appLabel ?: pkg
                    AsisLog.i("AsisAppBlockerService blocked forbidden app pkg=$pkg (remote=$isRemotelyBlocked)")
                    if (now - lastRemindAtMs >= REMIND_COOLDOWN_MS) {
                        lastRemindAtMs = now
                        triggerReminder(blockedLabel)
                    }
                    return@launch
                }

                if (rule == null || !rule.controlled) return@launch

                val usedSec = container.settings.getUsedSecondsToday()
                val limitSec = container.effectiveDailyLimitMinutes() * 60
                if (usedSec >= limitSec) {
                    withContext(Dispatchers.Main) {
                        performGlobalAction(GLOBAL_ACTION_HOME)
                    }
                    AsisLog.i("AsisAppBlockerService blocked time-limit app pkg=$pkg")
                    if (now - lastBlockedLockAtMs >= REMIND_COOLDOWN_MS) {
                        lastBlockedLockAtMs = now
                        triggerLockOverlay()
                    }
                }
            } catch (t: Throwable) {
                AsisLog.w("AsisAppBlockerService event error", t)
            }
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun triggerReminder(appLabel: String) {
        if (!Settings.canDrawOverlays(this)) return
        try {
            val intent = AssistantService.intent(this, AssistantService.ACTION_APP_BLOCKED_REMINDER)
                .putExtra(AssistantService.EXTRA_APP_LABEL, appLabel)
            startService(intent)
        } catch (t: Throwable) {
            AsisLog.w("AsisAppBlockerService cannot start reminder", t)
        }
    }

    private fun triggerLockOverlay() {
        if (!Settings.canDrawOverlays(this)) return
        try {
            startService(AssistantService.intent(this, AssistantService.ACTION_TEST_LOCK))
        } catch (t: Throwable) {
            AsisLog.w("AsisAppBlockerService cannot show lock overlay", t)
        }
    }

    companion object {
        const val RULE_FORBIDDEN = -1
        private const val REMIND_COOLDOWN_MS = 6_000L
        private const val EVENT_DEBOUNCE_MS = 400L

        @Volatile
        private var allowSystemSettingsUntilMs: Long = 0L

        fun allowSystemSettingsTemporarily(durationMs: Long = 120_000L) {
            allowSystemSettingsUntilMs = System.currentTimeMillis() + durationMs
        }

        private val PROTECTED_SETTINGS_PACKAGES = setOf(
            "com.android.settings",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller"
        )

        private val IGNORED_PACKAGES = setOf(
            "com.android.systemui",
            "com.android.launcher",
            "com.android.launcher3",
            "com.google.android.inputmethod.latin"
        )

        fun isServiceEnabled(context: Context): Boolean {
            val enabledFlag = runCatching {
                Settings.Secure.getInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED)
            }.getOrDefault(0)
            if (enabledFlag != 1) return false

            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false

            val full = ComponentName(context, AsisAppBlockerService::class.java).flattenToString()
            val short = "${context.packageName}/.${AsisAppBlockerService::class.java.simpleName}"
            val serviceSubpath = "${context.packageName}/vn.asis.assistant.service.${AsisAppBlockerService::class.java.simpleName}"
            return enabledServices.split(':').any { entry ->
                entry.equals(full, ignoreCase = true) ||
                    entry.equals(short, ignoreCase = true) ||
                    entry.equals(serviceSubpath, ignoreCase = true)
            }
        }
    }
}
