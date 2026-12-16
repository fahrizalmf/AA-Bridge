package dev.caraalink.radio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.MediaPlayer
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import dev.caraalink.diagnostics.DiagnosticLogger

/**
 * The car radio's player: one station at a time through MediaPlayer, sound over Bluetooth like any
 * phone app. It takes audio focus (Spotify and the like pause) and gives up when another app takes it.
 * Its MediaSession makes the steering wheel's next/previous (Bluetooth AVRCP) change station.
 * Main thread only.
 */
object RadioPlayer {
    enum class State { STOPPED, BUFFERING, PLAYING, ERROR }

    fun interface Listener {
        fun onChanged(state: State, station: Station?)
    }

    private val main = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var session: MediaSession? = null
    private var focus: AudioFocusRequest? = null
    private var logger: DiagnosticLogger? = null
    private var appContext: Context? = null
    private val listeners = LinkedHashSet<Listener>()

    var state = State.STOPPED
        private set
    var station: Station? = null
        private set
    /** What next/previous step through: the list the car screen shows. */
    var queue: List<Station> = emptyList()

    fun addListener(l: Listener) {
        listeners += l
        l.onChanged(state, station)
    }

    fun removeListener(l: Listener) {
        listeners -= l
    }

    fun play(context: Context, s: Station) {
        val app = context.applicationContext
        appContext = app
        if (logger == null) logger = DiagnosticLogger(app, "radio")
        releasePlayer()
        if (!requestFocus(app)) {
            logger?.log("radio: audio focus refused")
            set(State.ERROR, s)
            return
        }
        ensureSession(app)
        station = s
        RadioStations.setLastPlayed(app, s)
        set(State.BUFFERING, s)
        logger?.log("radio: ${s.name} <- ${s.url}")
        val mp = MediaPlayer()
        player = mp
        runCatching {
            mp.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            mp.setDataSource(s.url)
            mp.setOnPreparedListener {
                if (player !== it) return@setOnPreparedListener
                it.start()
                set(State.PLAYING, s)
            }
            mp.setOnErrorListener { p, what, extra ->
                if (player === p) {
                    logger?.log("radio: error $what/$extra on ${s.name}")
                    releasePlayer()
                    set(State.ERROR, s)
                }
                true
            }
            mp.setOnCompletionListener { p ->
                // A live stream "completes" when the server drops it: try the same station once more.
                if (player === p) main.postDelayed({ if (station == s && state == State.PLAYING) play(app, s) }, 1_000)
            }
            mp.prepareAsync()
        }.onFailure {
            logger?.log("radio: cannot open ${s.url}: $it")
            releasePlayer()
            set(State.ERROR, s)
        }
    }

    fun stop() {
        releasePlayer()
        abandonFocus()
        set(State.STOPPED, station)
    }

    fun toggle(context: Context) {
        val s = station ?: queue.firstOrNull() ?: return
        if (state == State.PLAYING || state == State.BUFFERING) stop() else play(context, s)
    }

    /** Playing or about to (buffering). */
    fun isActive() = state == State.PLAYING || state == State.BUFFERING

    fun next(context: Context, step: Int = 1) {
        if (queue.isEmpty()) return
        val i = queue.indexOfFirst { it.id == station?.id }
        val nextIndex = if (i < 0) 0 else ((i + step) % queue.size + queue.size) % queue.size
        play(context, queue[nextIndex])
    }

    private fun set(newState: State, s: Station?) {
        state = newState
        session?.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_STOP or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS,
                )
                .setState(
                    when (newState) {
                        State.PLAYING -> PlaybackState.STATE_PLAYING
                        State.BUFFERING -> PlaybackState.STATE_BUFFERING
                        State.ERROR -> PlaybackState.STATE_ERROR
                        State.STOPPED -> PlaybackState.STATE_STOPPED
                    },
                    PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f,
                )
                .build(),
        )
        if (s != null) {
            session?.setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, s.name)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, "Radio")
                    .build(),
            )
        }
        session?.isActive = newState == State.PLAYING || newState == State.BUFFERING
        listeners.toList().forEach { it.onChanged(newState, s) }
    }

    private fun ensureSession(context: Context) {
        if (session != null) return
        session = MediaSession(context, "AA Bridge radio").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = appContext?.let { toggle(it) } ?: Unit
                override fun onPause() = stop()
                override fun onStop() = stop()
                // Steering-wheel next/previous over Bluetooth: through CarButtons, so a button being taught
                // in Settings is recorded instead of acted on, and taught buttons are honoured.
                override fun onSkipToNext() = button(87) { next(it, 1) }
                override fun onSkipToPrevious() = button(88) { next(it, -1) }
            }, main)
        }
    }

    private fun button(keycode: Int, fallback: (Context) -> Unit) {
        val app = appContext ?: return
        if (!dev.caraalink.link.CarButtons.signal(app, dev.caraalink.link.ButtonIds.bt(keycode), logger)) fallback(app)
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            // Another app (Android Auto's music, a call) took over: the radio stops rather than talk over it.
            AudioManager.AUDIOFOCUS_LOSS -> main.post { stop() }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> main.post { player?.let { if (it.isPlaying) it.pause() } }
            AudioManager.AUDIOFOCUS_GAIN -> main.post { player?.let { if (state == State.PLAYING && !it.isPlaying) it.start() } }
        }
    }

    private fun requestFocus(context: Context): Boolean {
        val am = context.getSystemService(AudioManager::class.java) ?: return true
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setOnAudioFocusChangeListener(focusListener, main)
            .build()
        focus = req
        return am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonFocus() {
        val req = focus ?: return
        focus = null
        appContext?.getSystemService(AudioManager::class.java)?.abandonAudioFocusRequest(req)
    }

    private fun releasePlayer() {
        val p = player ?: return
        player = null
        runCatching { p.stop() }
        p.release()
    }
}
