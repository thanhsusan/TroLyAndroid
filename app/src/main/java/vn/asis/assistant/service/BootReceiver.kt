package vn.asis.assistant.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import vn.asis.assistant.appContainer
import vn.asis.core.common.AsisLog

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val enabled = context.appContainer.settings.assistantEnabled.first()
                if (enabled && Settings.canDrawOverlays(context)) {
                    AsisLog.i("BOOT_COMPLETED: starting AssistantService in specialUse mode")
                    ContextCompat.startForegroundService(
                        context,
                        AssistantService.intent(context, AssistantService.ACTION_START_BOOT)
                    )
                }
            } catch (t: Throwable) {
                AsisLog.e("BootReceiver failed", t)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
