package dev.caraalink.video

import android.app.Presentation
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Display
import android.view.Gravity
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import com.google.android.exoplayer2.C
import com.google.android.exoplayer2.ExoPlayer
import com.google.android.exoplayer2.PlaybackException
import com.google.android.exoplayer2.Player
import com.google.android.exoplayer2.audio.AudioAttributes
import com.google.android.exoplayer2.video.VideoSize
import dev.caraalink.R
import dev.caraalink.diagnostics.DiagnosticLogger
import dev.caraalink.link.BtMediaButtons
import dev.caraalink.link.CarMedia
import dev.caraalink.link.MediaAction
import dev.caraalink.radio.RadioPlayer
import dev.caraalink.youtube.YouTube
import dev.caraalink.youtube.YtMedia
import dev.caraalink.youtube.YtVideo
import java.util.concurrent.Executors
import dev.caraalink.settings.Lang

/**
 * YouTube as its own app on the car screen, run by AA Bridge itself: no YouTube app, no web page and no
 * phone screen sharing. NewPipe Extractor finds the videos (YouTube), ExoPlayer plays them (YtMedia);
 * sound goes out of the phone over Bluetooth like the radio's.
 *
 * Start page: trending music in Indonesia. Search with the on-car keyboard. Tap a video for the full-screen
 * player: tap the picture for the controls. Steering-wheel next/previous skip videos (CarMedia.youtube).
 */
class CarYouTubePresentation(
    context: Context,
    display: Display,
    private val onHome: () -> Unit,
    private val onOpenAa: (() -> Unit)? = null,
    private val onOpenRadio: (() -> Unit)? = null,
    /** Said to the dock's voice button on the car Home: open straight on its search results. */
    private val initialQuery: String? = null,
) : Presentation(context, display), CarBackHandler {

    private val main = Handler(Looper.getMainLooper())
    private val work = Executors.newSingleThreadExecutor { r -> Thread(r, "car-youtube").apply { isDaemon = true } }
    private val logger = DiagnosticLogger(context, "youtube")
    private lateinit var root: FrameLayout
    private lateinit var grid: LinearLayout
    private lateinit var section: TextView
    private lateinit var status: TextView
    private lateinit var retry: View
    private var keyboard: View? = null
    private var videos: List<YtVideo> = emptyList()
    private var lastLoad: () -> Unit = { loadTrending() }
    private var loadToken = 0

    // Player
    private var player: ExoPlayer? = null
    private var playerView: FrameLayout? = null
    private lateinit var videoBox: FrameLayout
    private lateinit var texture: TextureView
    private lateinit var spinner: ProgressBar
    private lateinit var controls: FrameLayout
    private lateinit var playTitle: TextView
    private lateinit var playChannel: TextView
    private lateinit var playButton: FrameLayout
    private lateinit var seek: SeekBar
    private lateinit var timeNow: TextView
    private lateinit var timeTotal: TextView
    private lateinit var playError: TextView
    private var playing = -1
    private var playToken = 0
    private var seeking = false
    private var bt: BtMediaButtons? = null

    private fun dp(v: Int) = CarUi.dp(context, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val backdrop = View(context).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TR_BL, intArrayOf(Color.parseColor("#59C62828"), Color.parseColor("#000B0D10"), CarUi.BACKGROUND))
        }
        // No dock on YouTube: the list has the screen to itself, with the car Home button in its header.
        root = FrameLayout(context).apply {
            setBackgroundColor(CarUi.BACKGROUND)
            addView(backdrop, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(browse(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        setContentView(root)
        if (initialQuery.isNullOrBlank()) loadTrending() else search(initialQuery.trim())
    }

    override fun onStop() {
        voice?.close()
        closePlayer()
        work.shutdownNow()
        super.onStop()
    }

    /** Car Back: player -> list, keyboard -> list; on the list it goes Home (false). */
    override fun back(): Boolean {
        if (voice?.isOpen == true) {
            voice?.close()
            return true
        }
        if (keyboard != null) {
            closeKeyboard()
            return true
        }
        if (playerView != null) {
            closePlayer()
            return true
        }
        return false
    }

    // ---- List ---------------------------------------------------------------------------------------

    private fun browse(): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(16), dp(20), dp(0))
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(CarUi.iconButton(context, R.drawable.car_ic_home, 48, CarUi.circle(CarUi.ACCENT_SOFT), CarUi.ACCENT, 24) { onHome() },
                LinearLayout.LayoutParams(dp(48), dp(48)).apply { rightMargin = dp(12) })
            addView(FrameLayout(context).apply {
                background = CarUi.circle(CarUi.APP_VIDEO)
                addView(ImageView(context).apply {
                    setImageResource(R.drawable.car_ic_video)
                    imageTintList = ColorStateList.valueOf(Color.WHITE)
                }, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
            }, LinearLayout.LayoutParams(dp(40), dp(40)))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(CarUi.text(context, Lang.str(context, R.string.car_tile_youtube), 20f, CarUi.TEXT, bold = true))
                section = CarUi.text(context, "", 13f, CarUi.MUTED).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
                addView(section)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(12) })
            addView(CarUi.button(context, Lang.str(context, R.string.car_yt_trending), icon = R.drawable.car_ic_video) { loadTrending() })
            addView(CarUi.iconButton(context, R.drawable.car_ic_search, 48, CarUi.circle(CarUi.GLASS_STRONG), CarUi.TEXT, 24) { openKeyboard() },
                LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(10) })
            addView(CarUi.iconButton(context, R.drawable.car_ic_mic, 48, CarUi.circle(CarUi.ACCENT), CarUi.ON_ACCENT, 24) { startVoice() },
                LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(10) })
        }
        addView(header)
        status = CarUi.text(context, "", 16f, CarUi.MUTED).apply { gravity = Gravity.CENTER; setPadding(0, dp(24), 0, dp(8)) }
        addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        retry = CarUi.button(context, Lang.str(context, R.string.car_yt_try_again), primary = true) { lastLoad() }.apply { visibility = View.GONE }
        addView(retry, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.CENTER_HORIZONTAL })
        grid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(16)) }
        addView(ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            addView(grid)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(12) })
    }

    private fun loadTrending() {
        lastLoad = { loadTrending() }
        load(Lang.str(context, R.string.car_yt_trending_title)) { YouTube.trending() }
    }

    private fun search(query: String) {
        lastLoad = { search(query) }
        load(Lang.str(context, R.string.car_yt_results_for, query)) { YouTube.search(query) }
    }

    private fun load(title: String, fetch: () -> List<YtVideo>) {
        val token = ++loadToken
        section.text = title
        grid.removeAllViews()
        showStatus(Lang.str(context, R.string.car_yt_loading), retry = false)
        runCatching {
            work.execute {
                val result = runCatching(fetch)
                main.post {
                    if (token != loadToken || !isShowing) return@post
                    result.onSuccess { list ->
                        videos = list
                        if (list.isEmpty()) showStatus(Lang.str(context, R.string.car_yt_nothing), retry = true) else showStatus(null, false)
                        fillGrid(list)
                    }.onFailure { e ->
                        logger.log("youtube: loading '$title' failed: $e")
                        showStatus(Lang.str(context, R.string.car_yt_load_failed), retry = true)
                    }
                }
            }
        }
    }

    private fun showStatus(text: String?, retry: Boolean) {
        status.text = text.orEmpty()
        status.visibility = if (text == null) View.GONE else View.VISIBLE
        this.retry.visibility = if (retry) View.VISIBLE else View.GONE
    }

    private fun fillGrid(list: List<YtVideo>) {
        grid.removeAllViews()
        val contentDp = CarUi.screenWidthDp(context) - CarUi.RAIL_DP - 40
        val cols = if (contentDp >= 760) 3 else 2
        val gap = 14
        val cardDp = (contentDp - gap * (cols - 1)) / cols
        list.chunked(cols).forEachIndexed { r, rowItems ->
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            rowItems.forEachIndexed { c, v ->
                row.addView(card(v, r * cols + c, cardDp), LinearLayout.LayoutParams(dp(cardDp), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (c > 0) leftMargin = dp(gap)
                })
            }
            grid.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (r > 0) topMargin = dp(16)
            })
        }
    }

    private fun card(v: YtVideo, index: Int, widthDp: Int): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        isClickable = true
        setOnClickListener { play(index) }
        val thumb = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val frame = FrameLayout(context).apply {
            background = CarUi.rounded(CarUi.SURFACE, dp(14))
            clipToOutline = true
            addView(thumb, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            if (v.durationSec > 0) addView(CarUi.text(context, duration(v.durationSec), 12f, Color.WHITE, bold = true).apply {
                setPadding(dp(6), dp(2), dp(6), dp(2))
                background = CarUi.rounded(Color.parseColor("#CC000000"), dp(6))
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
                rightMargin = dp(8); bottomMargin = dp(8)
            })
        }
        addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(widthDp * 9 / 16)))
        addView(CarUi.text(context, v.title, 15f, CarUi.TEXT, bold = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        addView(CarUi.text(context, v.channel, 13f, CarUi.MUTED).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(3) })
        CarImages.load(v.thumbnail) { bmp -> if (bmp != null) thumb.setImageBitmap(bmp) }
    }

    // ---- Search -------------------------------------------------------------------------------------

    private fun openKeyboard() {
        if (keyboard != null) return
        val kb = CarKeyboard(context, onClose = { closeKeyboard() }, onVoice = { closeKeyboard(); startVoice() }) { query ->
            closeKeyboard()
            if (query.isNotBlank()) search(query.trim())
        }
        keyboard = kb.view
        root.addView(kb.view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private var voice: CarVoice? = null

    private fun startVoice() {
        val v = voice ?: CarVoice(context, root, logger) { said -> search(said.trim()) }.also { voice = it }
        v.start()
    }

    private fun closeKeyboard() {
        keyboard?.let { root.removeView(it) }
        keyboard = null
    }

    // ---- Player -------------------------------------------------------------------------------------

    private fun play(index: Int) {
        val v = videos.getOrNull(index) ?: return
        playing = index
        val token = ++playToken
        ensurePlayerView()
        playTitle.text = v.title
        playChannel.text = v.channel
        playError.visibility = View.GONE
        spinner.visibility = View.VISIBLE
        seek.progress = 0
        timeNow.text = duration(0)
        timeTotal.text = duration(v.durationSec)
        showControls()
        val p = ensurePlayer()
        p.stop()
        p.clearMediaItems()
        // The radio and the video would talk over each other.
        RadioPlayer.stop()
        logger.log("youtube: opening ${v.url}")
        runCatching {
            work.execute {
                val result = runCatching { YtMedia.source(YouTube.resolve(v.url), logger) }
                main.post {
                    if (token != playToken || player == null) return@post
                    result.onSuccess { source ->
                        player?.setMediaSource(source)
                        player?.prepare()
                        player?.playWhenReady = true
                    }.onFailure { e ->
                        logger.log("youtube: can't play ${v.url}: $e")
                        showPlayError()
                    }
                }
            }
        }
    }

    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        val p = ExoPlayer.Builder(context).build()
        p.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        p.setVideoTextureView(texture)
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                spinner.visibility = if (state == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
                if (state == Player.STATE_READY && p.duration > 0) timeTotal.text = duration(p.duration / 1000)
                if (state == Player.STATE_ENDED) playNext(1)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                CarUi.setIcon(playButton, if (isPlaying) R.drawable.car_ic_pause else R.drawable.car_ic_play)
                if (isPlaying) hideControlsLater() else showControls()
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) = fitVideo(videoSize)

            override fun onPlayerError(error: PlaybackException) {
                logger.log("youtube: playback error ${error.errorCodeName}: ${error.message}")
                showPlayError()
            }
        })
        player = p
        // Steering-wheel buttons over Bluetooth reach the phone's newest player; claim them for the video.
        bt = BtMediaButtons(context.applicationContext, logger).also { it.start() }
        CarMedia.youtube = { action ->
            when (action) {
                MediaAction.NEXT -> playNext(1)
                MediaAction.PREVIOUS -> if ((player?.currentPosition ?: 0) > 5_000) player?.seekTo(0) else playNext(-1)
                MediaAction.PLAY_PAUSE -> togglePlay()
            }
            true
        }
        main.post(progressTick)
        return p
    }

    private fun closePlayer() {
        playToken++
        CarMedia.youtube = null
        main.removeCallbacks(progressTick)
        main.removeCallbacks(hideControls)
        bt?.stop()
        bt = null
        player?.release()
        player = null
        playerView?.let { root.removeView(it) }
        playerView = null
        playing = -1
    }

    private fun playNext(step: Int) {
        if (videos.isEmpty()) return
        val next = playing + step
        if (next in videos.indices) play(next) else showControls()
    }

    private fun togglePlay() {
        val p = player ?: return
        if (p.playbackState == Player.STATE_ENDED) p.seekTo(0)
        p.playWhenReady = !p.playWhenReady
    }

    private fun showPlayError() {
        spinner.visibility = View.GONE
        playError.visibility = View.VISIBLE
        showControls()
    }

    private fun fitVideo(size: VideoSize) {
        if (size.width <= 0 || size.height <= 0) return
        val w = videoBox.width
        val h = videoBox.height
        if (w <= 0 || h <= 0) {
            videoBox.post { if (videoBox.width > 0) fitVideo(size) }
            return
        }
        val ratio = size.width * size.pixelWidthHeightRatio / size.height
        val (tw, th) = if (w.toFloat() / h > ratio) (h * ratio).toInt() to h else w to (w / ratio).toInt()
        texture.layoutParams = FrameLayout.LayoutParams(tw, th, Gravity.CENTER)
    }

    private val progressTick = object : Runnable {
        override fun run() {
            val p = player ?: return
            if (!seeking && p.duration > 0) {
                seek.max = (p.duration / 1000).toInt()
                seek.progress = (p.currentPosition / 1000).toInt()
                timeNow.text = duration(p.currentPosition / 1000)
            }
            main.postDelayed(this, 500)
        }
    }

    private val hideControls = Runnable {
        if (player?.isPlaying == true && playError.visibility != View.VISIBLE) controls.visibility = View.GONE
    }

    private fun showControls() {
        if (!::controls.isInitialized) return
        controls.visibility = View.VISIBLE
        hideControlsLater()
    }

    private fun hideControlsLater() {
        main.removeCallbacks(hideControls)
        main.postDelayed(hideControls, 4_000)
    }

    private fun ensurePlayerView() {
        if (playerView != null) return
        texture = TextureView(context)
        videoBox = FrameLayout(context).apply {
            setBackgroundColor(Color.BLACK)
            addView(texture, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        }
        spinner = ProgressBar(context).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(CarUi.ACCENT)
        }
        playError = CarUi.text(context, Lang.str(context, R.string.car_yt_play_failed), 16f, CarUi.TEXT, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(14), dp(20), dp(14))
            background = CarUi.rounded(Color.parseColor("#CC1A1D21"), dp(16))
            visibility = View.GONE
        }
        controls = FrameLayout(context).apply {
            addView(topBar(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
            addView(centerControls(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            addView(bottomBar(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        }
        val view = FrameLayout(context).apply {
            setBackgroundColor(Color.BLACK)
            isClickable = true
            setOnClickListener { if (controls.visibility == View.VISIBLE) controls.visibility = View.GONE else showControls() }
            addView(videoBox, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(spinner, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER))
            addView(controls, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(playError, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER).apply {
                topMargin = dp(150)
            })
        }
        playerView = view
        root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun topBar(): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(14), dp(20), dp(28))
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.parseColor("#CC000000"), Color.TRANSPARENT))
        addView(CarUi.iconButton(context, R.drawable.car_ic_back, 52, CarUi.circle(CarUi.GLASS), CarUi.TEXT, 26) { closePlayer() })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            playTitle = CarUi.text(context, "", 18f, CarUi.TEXT, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
            playChannel = CarUi.text(context, "", 13f, CarUi.MUTED).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
            addView(playTitle)
            addView(playChannel)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(14) })
    }

    private fun centerControls(): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        fun add(v: View, size: Int, gapLeft: Int) = addView(v, LinearLayout.LayoutParams(dp(size), dp(size)).apply { leftMargin = dp(gapLeft) })
        // Over the video: white icons with no discs, and the accent rounded-square play button in the middle.
        add(CarUi.skipButton(context, R.drawable.car_ic_prev, 60, Color.WHITE) { playNext(-1) }, 60, 0)
        add(CarUi.skipButton(context, R.drawable.car_ic_replay10, 60, Color.WHITE) { seekBy(-10_000) }, 60, 18)
        playButton = CarUi.playButton(context, R.drawable.car_ic_pause, 80) { togglePlay(); showControls() }
        add(playButton, 80, 22)
        add(CarUi.skipButton(context, R.drawable.car_ic_forward10, 60, Color.WHITE) { seekBy(10_000) }, 60, 22)
        add(CarUi.skipButton(context, R.drawable.car_ic_next, 60, Color.WHITE) { playNext(1) }, 60, 18)
    }

    private fun bottomBar(): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(24), dp(28), dp(24), dp(16))
        background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(Color.parseColor("#CC000000"), Color.TRANSPARENT))
        timeNow = CarUi.text(context, "0:00", 14f, CarUi.TEXT, bold = true)
        timeTotal = CarUi.text(context, "0:00", 14f, CarUi.MUTED, bold = true)
        seek = SeekBar(context).apply {
            progressTintList = ColorStateList.valueOf(CarUi.ACCENT)
            thumbTintList = ColorStateList.valueOf(CarUi.ACCENT)
            progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#66FFFFFF"))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (fromUser) timeNow.text = duration(progress.toLong())
                }

                override fun onStartTrackingTouch(bar: SeekBar) {
                    seeking = true
                    main.removeCallbacks(hideControls)
                }

                override fun onStopTrackingTouch(bar: SeekBar) {
                    seeking = false
                    player?.seekTo(bar.progress * 1000L)
                    hideControlsLater()
                }
            })
        }
        addView(timeNow)
        addView(seek, LinearLayout.LayoutParams(0, dp(40), 1f).apply { leftMargin = dp(10); rightMargin = dp(10) })
        addView(timeTotal)
    }

    private fun seekBy(ms: Long) {
        val p = player ?: return
        val target = (p.currentPosition + ms).coerceAtLeast(0)
        p.seekTo(if (p.duration > 0) target.coerceAtMost(p.duration) else target)
        showControls()
    }

    companion object {
        /** 3:07, 1:02:45. */
        fun duration(totalSec: Long): String {
            val s = totalSec.coerceAtLeast(0)
            val h = s / 3600
            val m = (s % 3600) / 60
            val sec = s % 60
            return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
        }
    }
}
