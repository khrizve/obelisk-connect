package com.sorcerer.obelisk.capture

import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.sorcerer.obelisk.net.ObeliskService

class ScreenConsentActivity : AppCompatActivity() {

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val intent = Intent(this, ObeliskService::class.java).apply {
                action = ObeliskService.ACTION_GRANT_PROJECTION
                putExtra(ObeliskService.EXTRA_PROJECTION_RESULT_CODE, result.resultCode)
                putExtra(ObeliskService.EXTRA_PROJECTION_DATA, result.data)
            }
            ContextCompat.startForegroundService(this, intent)
        } else {
            startService(Intent(this, ObeliskService::class.java).apply {
                action = ObeliskService.ACTION_DENY_PROJECTION
            })
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(ObeliskService.NOTIF_SCREEN_PROMPT_ID)

        val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projectionLauncher.launch(mgr.createScreenCaptureIntent())
    }
}
