package dev.caraalink.media

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.caraalink.link.MediaAction
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArraySet

/** What a music app on the phone is playing, for the car Home's media card. */
data class NowPlaying(
    /** The app's package, or null when Android only says "music is playing". */
    val packageName: String?,
    val title: String,
    val artist: String,
    val art: Bitmap?,
    val artUrl: String?,
    val playing: Boolean,
)

/**
 * Music apps on the phone (Spotify, YouTube Music, ...), three ways, best first:
 *
 * 1. Media sessions, with notification access: any app, with its cover art and buttons. Android only shows
 *    other apps' sessions to a notification listener, and Play Protect blocks sideloading apps that declare
 *    one in Indonesia, so the listener (MediaListenerService) is only in the "full" build (debugTouch).
 * 2. Spotify's "Device broadcast status" (Spotify > Settings): track, artist and cover; no permission.
 * 3. Android saying music is playing (AudioManager.isMusicActive): "Music on your phone".
 *
 * Buttons go to the session when there is one, otherwise as media keys (the playing app gets them).
 */
object PhoneMedia {
    fun interface Listener {
        fun onChanged(now: NowPlaying?)
    }

    const val SPOTIFY = "com.spotify.music"

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<Listener>()
    private var app: Context? = null
    private var started = 0

    @Volatile var current: NowPlaying? = null
        private set

    private var fromSession: NowPlaying? = null
    private var fromSpotify: NowPlaying? = null
    private var spotifyAt = 0L
    private var musicActive = false

    private var sessions: MediaSessionManager? = null
    private var controller: MediaController? = null

    fun addListener(l: Listener) {
        listeners += l
        l.onChanged(current)
    }

    fun removeListener(l: Listener) {
        listeners -= l
    }

    /** True when this build has notification access to read other apps' players and the owner turned it on. */
    fun hasSessionAccess(context: Context): Boolean =
        NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

    /** Start watching (car Home on screen). Counted, main thread. */
    fun start(context: Context) {
        if (started++ > 0) return
        val c = context.applicationContext
        app = c
        val filter = IntentFilter().apply {
            addAction("com.spotify.music.metadatachanged")
            addAction("com.spotify.music.playbackstatechanged")
        }
        runCatching { ContextCompat.registerReceiver(c, spotify, filter, ContextCompat.RECEIVER_EXPORTED) }
        startSessions(c)
        main.post(poll)
    }

    fun stop() {
        if (started == 0 || --started > 0) return
        val c = app ?: return
        runCatching { c.unregisterReceiver(spotify) }
        main.removeCallbacks(poll)
        sessions?.removeOnActiveSessionsChangedListener(sessionsChanged)
        sessions = null
        watch(null)
    }

    fun control(context: Context, action: MediaAction) {
        val c = controller
        if (c != null) {
            val t = c.transportControls
            when (action) {
                MediaAction.NEXT -> t.skipToNext()
                MediaAction.PREVIOUS -> t.skipToPrevious()
                MediaAction.PLAY_PAUSE -> if (c.playbackState?.state == PlaybackState.STATE_PLAYING) t.pause() else t.play()
            }
            return
        }
        val am = context.getSystemService(AudioManager::class.java) ?: return
        val now = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, action.androidKeyCode, 0))
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, action.androidKeyCode, 0))
    }

    /** The app's own icon and name, as the launcher shows them. */
    fun appIcon(context: Context, pkg: String?): Drawable? =
        pkg?.let { runCatching { context.packageManager.getApplicationIcon(it) }.getOrNull() }

    fun appName(context: Context, pkg: String?): String? = pkg?.let {
        runCatching { context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(it, 0)).toString() }.getOrNull()
    }

    // ---- 1. Media sessions (full build) -------------------------------------------------------------

    private val sessionsChanged = MediaSessionManager.OnActiveSessionsChangedListener { list -> pick(list) }

    private fun startSessions(c: Context) {
        if (!hasSessionAccess(c)) return
        val msm = c.getSystemService(MediaSessionManager::class.java) ?: return
        val component = ComponentName(c, MediaListenerService::class.java)
        runCatching {
            msm.addOnActiveSessionsChangedListener(sessionsChanged, component, main)
            sessions = msm
            pick(msm.getActiveSessions(component))
        }
    }

    /** The playing app's session (not AA Bridge's own radio), else the most recent one. */
    private fun pick(list: List<MediaController>?) {
        val others = list.orEmpty().filter { it.packageName != app?.packageName }
        watch(others.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: others.firstOrNull())
    }

    private val controllerCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = readController()
        override fun onMetadataChanged(metadata: MediaMetadata?) = readController()
        override fun onSessionDestroyed() = watch(null)
    }

    private fun watch(c: MediaController?) {
        if (controller?.sessionToken == c?.sessionToken && c != null) return readController()
        controller?.unregisterCallback(controllerCallback)
        controller = c
        c?.registerCallback(controllerCallback, main)
        readController()
    }

    private fun readController() {
        val c = controller
        val meta = c?.metadata
        fromSession = if (c == null || meta == null) null else NowPlaying(
            packageName = c.packageName,
            title = meta.getString(MediaMetadata.METADATA_KEY_TITLE) ?: meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE).orEmpty(),
            artist = meta.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE).orEmpty(),
            art = meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: meta.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: meta.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON),
            artUrl = meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI) ?: meta.getString(MediaMetadata.METADATA_KEY_ART_URI),
            playing = c.playbackState?.state == PlaybackState.STATE_PLAYING || c.playbackState?.state == PlaybackState.STATE_BUFFERING,
        )
        publish()
    }

    // ---- 2. Spotify broadcasts ----------------------------------------------------------------------

    private val spotify = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            spotifyAt = SystemClock.elapsedRealtime()
            val old = fromSpotify
            fromSpotify = when (intent.action) {
                "com.spotify.music.metadatachanged" -> {
                    val id = intent.getStringExtra("id").orEmpty()
                    val sameTrack = old != null && old.artUrl?.contains(id.substringAfterLast(':')) == true && id.isNotEmpty()
                    NowPlaying(
                        SPOTIFY,
                        intent.getStringExtra("track").orEmpty(),
                        intent.getStringExtra("artist").orEmpty(),
                        null,
                        if (sameTrack) old?.artUrl else null,
                        old?.playing ?: true,
                    ).also { if (!sameTrack && id.isNotEmpty()) fetchSpotifyCover(id) }
                }
                else -> (old ?: NowPlaying(SPOTIFY, "Spotify", "", null, null, false))
                    .copy(playing = intent.getBooleanExtra("playing", false))
            }
            publish()
        }
    }

    /** Spotify's public oEmbed gives the cover of a track without signing in. */
    private fun fetchSpotifyCover(id: String) {
        val trackId = id.substringAfterLast(':')
        Thread({
            val cover = runCatching {
                val url = URL("https://open.spotify.com/oembed?url=" + java.net.URLEncoder.encode("https://open.spotify.com/track/$trackId", "UTF-8"))
                val conn = (url.openConnection() as HttpURLConnection).apply { connectTimeout = 8_000; readTimeout = 8_000 }
                try {
                    JSONObject(conn.inputStream.bufferedReader().readText()).optString("thumbnail_url").takeIf { it.isNotBlank() }
                } finally {
                    conn.disconnect()
                }
            }.getOrNull() ?: return@Thread
            main.post {
                val now = fromSpotify ?: return@post
                fromSpotify = now.copy(artUrl = "$cover#$trackId")
                publish()
            }
        }, "spotify-cover").apply { isDaemon = true }.start()
    }

    // ---- 3. Android says music plays ----------------------------------------------------------------

    private val poll = object : Runnable {
        override fun run() {
            val c = app ?: return
            val active = c.getSystemService(AudioManager::class.java)?.isMusicActive == true
            if (active != musicActive) {
                musicActive = active
                publish()
            }
            main.postDelayed(this, 2_000)
        }
    }

    private fun publish() {
        val spotifyFresh = fromSpotify?.takeIf { it.playing || SystemClock.elapsedRealtime() - spotifyAt < 30 * 60_000 }
        val next = when {
            fromSession?.playing == true -> fromSession
            spotifyFresh?.playing == true -> spotifyFresh
            // Something plays but no app said what (and it isn't AA Bridge's radio).
            musicActive && !dev.caraalink.radio.RadioPlayer.isActive() -> fromSession?.copy(playing = true)
                ?: spotifyFresh?.copy(playing = true)
                ?: NowPlaying(null, "", "", null, null, true)
            else -> fromSession ?: spotifyFresh
        }
        if (next == current) return
        current = next
        for (l in listeners) l.onChanged(next)
    }
}
