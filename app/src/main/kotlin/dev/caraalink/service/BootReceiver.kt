package dev.caraalink.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * The phone started (or MFLink was just updated): be ready again, so turning the hotspot on in the car is
 * all it takes -- the head unit joins and MFLink connects without opening the app.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, "android.intent.action.QUICKBOOT_POWERON" ->
                UsbLinkForegroundService.watchHotspot(context)
        }
    }
}
