package dev.caraalink.link

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.AudioTrack
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import dev.caraalink.diagnostics.DiagnosticLogger

/**
 * Steering-wheel buttons that arrive over Bluetooth (AVRCP), handed to Android Auto the way a real
 * head unit sends them (AaSessionProbe.sendKey).
 *
 * Seen on a factory Suzuki unit: next/previous work over plain Bluetooth, but not while AA Bridge is
 * connected. With Android Auto projecting, the Bluetooth button can end up at a media session that
 * does nothing with it. This session asks Android to send media buttons here instead: Android gives
 * them to the session of the app that most recently started playing audio, so a short burst of
 * silence (no audio focus requested, so nothing else pauses) makes AA Bridge that app again whenever
 * another player starts. Every button that reaches the phone is logged, so a log also shows whether
 * the head unit sends any at all.
 *
 * Only while Android Auto is on the car screen: in mirror mode the phone's own apps get the buttons.
 * Main thread only.
 */
class BtMediaButtons(private val context: Context, private val logger: DiagnosticLogger) {
    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private var session: MediaSession? = null
    private var silenceUntil = 0L
    private var lastClaim = 0L

    private val playback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) {
            // Our own burst also lands here; anything outside it is another player starting or stopping.
            if (SystemClock.elapsedRealtime() < silenceUntil + SELF_ECHO_MS) return
            if (configs.any { it.audioAttributes.usage == AudioAttributes.USAGE_MEDIA }) claim("another player changed")
        }
    }

    val running: Boolean get() = session != null

    fun start() {
        if (session != null) return
        val s = MediaSession(context, "AA Bridge steering wheel")
        s.setCallback(object : MediaSession.Callback() {
            override fun onMediaButtonEvent(intent: Intent): Boolean {
                @Suppress("DEPRECATION")
                val event = intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return false
                logger.log("media button ${KeyEvent.keyCodeToString(event.keyCode)} action=${event.action} repeat=${event.repeatCount} from device ${event.deviceId}")
                if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) return true
                forward(event.keyCode, "media button")
                return true
            }

            // Bluetooth's AVRCP target usually calls these directly instead of sending a KeyEvent.
            override fun onSkipToNext() = forward(KeyEvent.KEYCODE_MEDIA_NEXT, "skipToNext")
            override fun onSkipToPrevious() = forward(KeyEvent.KEYCODE_MEDIA_PREVIOUS, "skipToPrevious")
            override fun onPlay() = forward(KeyEvent.KEYCODE_MEDIA_PLAY, "play")
            override fun onPause() = forward(KeyEvent.KEYCODE_MEDIA_PAUSE, "pause")
            override fun onStop() = forward(KeyEvent.KEYCODE_MEDIA_PAUSE, "stop")
        }, main)
        s.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                        PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE,
                )
                .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                .build(),
        )
        s.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Android Auto").build())
        s.isActive = true
        session = s
        runCatching { audio.registerAudioPlaybackCallback(playback, main) }
        logger.log("steering wheel: listening for Bluetooth media buttons")
        claim("Android Auto started")
    }

    fun stop() {
        val s = session ?: return
        session = null
        runCatching { audio.unregisterAudioPlaybackCallback(playback) }
        s.isActive = false
        s.release()
        logger.log("steering wheel: stopped listening for Bluetooth media buttons")
    }

    private fun forward(raw: Int, how: String) {
        val keycode = toAaKey(raw) ?: run {
            logger.log("steering wheel: $how ${KeyEvent.keyCodeToString(raw)} has no Android Auto equivalent")
            return
        }
        val sent = dev.caraalink.aa.AaSessionProbe.active?.sendKey(keycode) ?: false
        logger.log("steering wheel: $how -> ${KeyEvent.keyCodeToString(keycode)} ${if (sent) "sent to Android Auto" else "dropped: Android Auto not running"}")
    }

    /** Plays a moment of silence so Android routes media buttons to this session (see class comment). */
    private fun claim(why: String) {
        val now = SystemClock.elapsedRealtime()
        if (session == null || now - lastClaim < MIN_CLAIM_GAP_MS) return
        lastClaim = now
        silenceUntil = now + SILENCE_MS
        Thread({ playSilence() }, "bt-buttons-claim").apply { isDaemon = true }.start()
        logger.log("steering wheel: claiming media buttons ($why)")
    }

    private fun playSilence() {
        val rate = 16_000
        val frames = rate * SILENCE_MS.toInt() / 1000
        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(frames * 2)
                .build()
        }.getOrNull() ?: return
        runCatching {
            track.write(ShortArray(frames), 0, frames)
            track.play()
            Thread.sleep(SILENCE_MS + 50)
        }
        runCatching { track.stop() }
        track.release()
    }

    private companion object {
        /** Onto the key codes AaServiceDiscovery.MEDIA_KEYCODES offers Android Auto. */
        fun toAaKey(keycode: Int): Int? = when (keycode) {
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> keycode
            KeyEvent.KEYCODE_HEADSETHOOK -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> KeyEvent.KEYCODE_MEDIA_NEXT
            KeyEvent.KEYCODE_MEDIA_REWIND -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            KeyEvent.KEYCODE_MEDIA_STOP -> KeyEvent.KEYCODE_MEDIA_PAUSE
            else -> null
        }

        const val SILENCE_MS = 250L
        /** Our own track's start/stop callbacks arrive a little after it ends. */
        const val SELF_ECHO_MS = 1_500L
        /** Never more often than this, so two apps can't keep re-claiming against each other. */
        const val MIN_CLAIM_GAP_MS = 3_000L
    }
}
