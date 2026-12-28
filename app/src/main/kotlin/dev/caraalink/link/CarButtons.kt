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

    /**
     * The car went away (head unit off, connection lost): stop the radio, and pause a music app that is
     * playing, which would otherwise carry on from the phone's own speaker once the car's Bluetooth is gone.
     * YouTube stops with its car screen. Off in Settings ("Stop everything when the car goes off").
     */
    fun stopAll(context: Context, logger: DiagnosticLogger?, reason: String) = main.post {
        val app = context.applicationContext
        if (!dev.caraalink.settings.AppSettings.stopWithCar(app)) return@post
        youtube = null
        val radio = RadioPlayer.isActive()
        if (radio) RadioPlayer.stop()
        val am = app.getSystemService(AudioManager::class.java)
        // The radio holds audio focus while it plays, so nothing else is playing then.
        val music = !radio && am?.isMusicActive == true
        if (music) {
            val t = SystemClock.uptimeMillis()
            am?.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
            am?.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
        }
        logger?.log("car gone ($reason): ${listOfNotNull("radio stopped".takeIf { radio }, "music paused".takeIf { music }).ifEmpty { listOf("nothing playing") }.joinToString()}")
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

    /** Everything the car or Bluetooth sent, background traffic included: the teaching screen shows it live. */
    @Volatile var heard = 0
        private set
    @Volatile var lastHeard: String? = null
        private set

    /** @return true when [id] was used: recorded for teaching, or acted on as a button. */
    fun signal(context: Context, id: String, logger: DiagnosticLogger?): Boolean {
        val now = SystemClock.elapsedRealtime()
        heard++
        lastHeard = id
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
