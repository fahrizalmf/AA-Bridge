package dev.caraalink.link

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.view.KeyEvent
import dev.caraalink.diagnostics.DiagnosticLogger
import dev.caraalink.settings.AppSettings

/**
 * Car buttons -> the phone's active media session (Spotify, YouTube Music, ...).
 *
 * Music already plays on the phone and reaches the car over Bluetooth, so the media key goes to the
 * phone itself through AudioManager, the same path a Bluetooth headset button takes. That works whether
 * or not Android Auto is on the car screen, and needs no permission.
 */
class MediaKeys(private val context: Context, private val logger: DiagnosticLogger) {
    private val debounce = KeyDebouncer()

    /** @return true when the key was used (learned or sent as a media key). */
    fun onCarKey(code: Int): Boolean {
        val now = SystemClock.elapsedRealtime()
        CarKeyLearner.offer(code, now)?.let { learned ->
            AppSettings.setLearnedCarKeys(context, CarKeys.bind(AppSettings.learnedCarKeys(context), learned.code, learned.action))
            logger.log("car key $code learned as ${learned.action}")
            return true
        }
        if (!AppSettings.steeringKeysEnabled(context)) return false
        val action = CarKeys.resolve(code, AppSettings.learnedCarKeys(context)) ?: return false
        if (!debounce.accept(code, now)) {
            logger.log("car key $code repeated within the debounce window, ignored")
            return true
        }
        send(action)
        logger.log("car key $code -> $action")
        return true
    }

    fun send(action: MediaAction) {
        // While Android Auto runs, a head unit's keys belong to it (it skips in whatever app plays in AA).
        if (dev.caraalink.aa.AaSessionProbe.active?.sendKey(action.androidKeyCode) == true) return
        val am = context.getSystemService(AudioManager::class.java) ?: return
        val t = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, action.androidKeyCode, 0))
        am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, action.androidKeyCode, 0))
    }
}
