package dev.caraalink.video

import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import dev.caraalink.service.UsbLinkForegroundService

/**
 * Invisible: asks Android's own "start recording or casting?" question, then hands the answer to the
 * service. Android asks every time; an app can't keep the permission.
 */
class MirrorConsentActivity : ComponentActivity() {
    private val consent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            startService(
                Intent(this, UsbLinkForegroundService::class.java)
                    .setAction(UsbLinkForegroundService.ACTION_START_MIRROR)
                    .putExtra(UsbLinkForegroundService.EXTRA_MIRROR_CODE, result.resultCode)
                    .putExtra(UsbLinkForegroundService.EXTRA_MIRROR_DATA, data),
            )
        }
        finish()
    }

    // The language chosen in Settings (Lang), not only the phone's.
    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(dev.caraalink.settings.Lang.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return // the consent dialog is already up
        consent.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
    }

    companion object {
        fun start(context: Context) {
            context.startActivity(Intent(context, MirrorConsentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, UsbLinkForegroundService::class.java).setAction(UsbLinkForegroundService.ACTION_STOP_MIRROR))
        }
    }
}
