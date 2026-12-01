package dev.caraalink.video

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent

/**
 * Lets the car's touchscreen drive the phone while it is mirrored. Android only lets an app touch other
 * apps through an accessibility service the owner switches on themselves (Settings > Accessibility).
 * It reads no screen content: it only performs gestures and the Back action while mirroring is on.
 */
class MirrorTouchService : AccessibilityService() {
    override fun onServiceConnected() {
        instance = this
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    private fun play(stroke: GestureRecorder.Stroke): Boolean {
        val pts = stroke.points
        if (pts.isEmpty()) return false
        val path = Path().apply {
            moveTo(pts[0].first, pts[0].second)
            if (pts.size == 1) lineTo(pts[0].first, pts[0].second)
            for (i in 1 until pts.size) lineTo(pts[i].first, pts[i].second)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, stroke.durationMs))
            .build()
        return runCatching { dispatchGesture(gesture, null, null) }.getOrDefault(false)
    }

    companion object {
        @Volatile private var instance: MirrorTouchService? = null

        val connected: Boolean get() = instance != null

        /** Phone-pixel stroke; false when the service is off. */
        fun dispatch(stroke: GestureRecorder.Stroke): Boolean = instance?.play(stroke) ?: false

        fun back(): Boolean = instance?.performGlobalAction(GLOBAL_ACTION_BACK) ?: false

        /** Switched on in Settings, even if Android hasn't bound it yet. */
        fun isEnabled(context: Context): Boolean {
            val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            val me = "${context.packageName}/${MirrorTouchService::class.java.name}"
            val meShort = "${context.packageName}/.video.MirrorTouchService"
            return enabled.split(':').any { it.equals(me, ignoreCase = true) || it.equals(meShort, ignoreCase = true) }
        }
    }
}
