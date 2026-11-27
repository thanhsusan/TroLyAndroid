package vn.asis.assistant

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import vn.asis.assistant.service.AssistantService

class ActivateActivity : Activity() {
    override fun onResume() {
        super.onResume()
        val hasAudio = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (hasAudio) {
            ContextCompat.startForegroundService(
                this,
                AssistantService.intent(this, AssistantService.ACTION_UPGRADE)
            )
        } else {
            startActivity(Intent(this, MainActivity::class.java))
        }
        finish()
    }
}
