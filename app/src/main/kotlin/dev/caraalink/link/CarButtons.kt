package dev.caraalink.link

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import dev.caraalink.diagnostics.DiagnosticLogger
import dev.caraalink.radio.RadioPlayer
import dev.caraalink.settings.AppSettings

/**
 * Where a steering-wheel next/previous/play goes, in this order:
 * 1. the car's YouTube player, while a video is open on the car,
 * 2. the radio, while it plays,
 * 3. Android Auto, while it runs (it skips in whatever plays inside it),
 * 4. the phone's own music app (Spotify, YouTube Music, ...), like a Bluetooth headset button.
 */
object CarMedia {
    private val main = Handler(Looper.getMainLooper())

    /** Set by the car's YouTube player while a video is open; returns true when it used the action. */
    @Volatile var youtube: ((MediaAction) -> Boolean)? = null

    fun perform(context: Context, action: MediaAction, logger: DiagnosticLogger?) = main.post {
        val app = context.applicationContext
        val target = when {
            youtube?.invoke(action) == true -> "YouTube"
            RadioPlayer.state == RadioPlayer.State.PLAYING || RadioPlayer.state == RadioPlayer.State.BUFFERING -> {
                when (action) {
                    MediaAction.NEXT -> RadioPlayer.next(app, 1)
                    MediaAction.PREVIOUS -> RadioPlayer.next(app, -1)
                    MediaAction.PLAY_PAUSE -> RadioPlayer.stop()
                }
                "radio"
            }
            dev.caraalink.aa.AaSessionProbe.active?.sendKey(action.androidKeyCode) == true -> "Android Auto"
            else -> {
                val am = app.getSystemService(AudioManager::class.java)
                val t = SystemClock.uptimeMillis()
                am?.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, action.androidKeyCode, 0))
                am?.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, action.androidKeyCode, 0))
                "phone music"
            }
        }
        logger?.log("steering: $action -> $target")
    }
}

/**
 * Everything the car (or Bluetooth) sends that might be a steering-wheel button comes through [signal]:
 * recorded while the owner is teaching a button (Settings), otherwise matched against the taught and
 * default buttons and acted on (CarMedia).
 */
object CarButtons {
    private val learner = ButtonLearner()
    private val debounce = KeyDebouncer()

    /** Teaching: called with the id that arrived on both presses. Any thread. */
    @Volatile var onLearned: ((id: String, action: MediaAction) -> Unit)? = null
    /** Teaching: the first press of something arrived; press once more. Any thread. */
    @Volatile var onFirstPress: ((id: String) -> Unit)? = null

    /** The last thing the car sent that wasn't background traffic, for the Settings screen. */
    @Volatile var lastSignal: Pair<String, Long>? = null
        private set

    fun startLearning(action: MediaAction) = learner.start(action, SystemClock.elapsedRealtime())

    fun cancelLearning() {
        learner.cancel()
        onLearned = null
        onFirstPress = null
    }

    fun isLearning() = learner.isLearning(SystemClock.elapsedRealtime())

    /** @return true when [id] was used: recorded for teaching, or acted on as a button. */
    fun signal(context: Context, id: String, logger: DiagnosticLogger?): Boolean {
        val now = SystemClock.elapsedRealtime()
        val before = learner.lastSeen(id)
        if (ButtonIds.isPress(id) || before == null || now - before > 30_000) lastSignal = id to now
        val learning = learner.isLearning(now)
        val result = learner.offer(id, now)
        if (learning) {
            result.learned?.let { action ->
                AppSettings.setLearnedButtons(context, ButtonIds.bind(AppSettings.learnedButtons(context), id, action))
                logger?.log("steering: ${ButtonIds.describe(id)} [$id] taught as $action")
                onLearned?.invoke(id, action)
            }
            if (result.firstPress) {
                logger?.log("steering: teaching, first press ${ButtonIds.describe(id)} [$id]")
                onFirstPress?.invoke(id)
            }
            // While teaching, buttons only teach.
            return ButtonIds.isPress(id) || result.learned != null || result.firstPress
        }
        if (!AppSettings.steeringKeysEnabled(context)) return false
        val action = ButtonIds.resolve(id, AppSettings.learnedButtons(context)) ?: return false
        if (!debounce.accept(id.hashCode(), now)) return true
        logger?.log("steering: ${ButtonIds.describe(id)} -> $action")
        CarMedia.perform(context, action, logger)
        return true
    }
}
