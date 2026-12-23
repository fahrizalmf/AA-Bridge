package dev.caraalink.video

import android.app.Presentation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.caraalink.R
import dev.caraalink.diagnostics.DiagnosticLogger
import dev.caraalink.radio.RadioPlayer
import dev.caraalink.radio.RadioStations
import dev.caraalink.radio.Station
import dev.caraalink.settings.Lang

/**
 * Online radio on the car screen, Android Auto media style: the station's logo blown up and blurred
 * behind everything (Android 12+; a tinted glow before that), a see-through now-playing panel with big
 * round controls, and the station list as glass rows with each station's logo. Popular / Favourites /
 * Search (on-car keyboard). Sound is the phone's over Bluetooth; the steering wheel's next/previous change
 * station (RadioPlayer's MediaSession). Leaving the screen keeps the radio playing.
 */
class CarRadioPresentation(
    context: Context,
    display: Display,
    private val onHome: () -> Unit,
    private val onOpenAa: (() -> Unit)? = null,
    private val onOpenYouTube: (() -> Unit)? = null,
) : Presentation(context, display) {

    private val main = Handler(Looper.getMainLooper())
    private val logger = DiagnosticLogger(context, "radio")
    private lateinit var root: FrameLayout
    private lateinit var blur: ImageView
    private lateinit var glow: View
    private lateinit var art: FrameLayout
    private lateinit var artImage: ImageView
    private lateinit var artInitials: TextView
    private lateinit var nowName: TextView
    private lateinit var nowDetail: TextView
    private lateinit var nowState: TextView
    private lateinit var playButton: FrameLayout
    private var maxArtDp = 148
    private lateinit var favButton: FrameLayout
    private lateinit var list: LinearLayout
    private lateinit var tabPopular: TextView
    private lateinit var tabFavorites: TextView
    private var popular: List<Station> = emptyList()
    private var showing: List<Station> = emptyList()
    private var tab = Tab.POPULAR
    private var searchLabel: String? = null
    private var keyboard: View? = null
    private var shownLogo: String? = "\u0000"
    private var markedId: String? = "\u0000"
    private var compact = false

    private enum class Tab { POPULAR, FAVORITES, SEARCH }

    private val listener = RadioPlayer.Listener { state, station -> main.post { render(state, station) } }

    private fun dp(v: Int) = CarUi.dp(context, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        blur = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = if (CarUi.dark) 0.55f else 0.22f }
        glow = View(context)
        val backdrop = FrameLayout(context).apply {
            addView(glow, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(blur, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            // Darken towards the list so its text stays readable over any logo.
            addView(View(context).apply {
                val shade = if (CarUi.dark) intArrayOf(Color.parseColor("#330B0D10"), Color.parseColor("#D90B0D10"))
                    else intArrayOf(Color.parseColor("#33EEF0F3"), Color.parseColor("#E6EEF0F3"))
                background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, shade)
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        val widthDp = CarUi.screenWidthDp(context)
        compact = widthDp < 860
        // The panel's inner width decides the controls' size so nothing is cut off on a narrow screen.
        val panelInnerDp = ((widthDp - CarUi.RAIL_DP - 44 - 18) * 0.42f).toInt() - 36
        // Height left above the dock decides how big the station artwork can be.
        maxArtDp = (CarUi.screenHeightDp(context) - CarUi.DOCK_DP - 330).coerceIn(72, 148)
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(22), dp(18), dp(22), dp(18))
            addView(nowPlaying(panelInnerDp), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.42f))
            addView(stationPanel(), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.58f).apply { leftMargin = dp(18) })
        }
        val rail = CarUi.rail(context, CarUi.Rail.RADIO, onHome = onHome, onAa = onOpenAa, onYouTube = onOpenYouTube, onRadio = {},
            onVoice = { CarVoice(context, root, logger) { said -> searchStations(said.trim()) }.start() })
        root = FrameLayout(context).apply { addView(CarUi.withRail(context, rail, content, backdrop)) }
        setContentView(root)
        setBackdrop(null, CarUi.APP_RADIO[1])

        popular = RadioStations.cached(context)
        showTab(Tab.POPULAR)
        // Refresh in the background; the cached list is already showing.
        Thread({
            val fresh = RadioStations.fetchIndonesia(context, logger)
            main.post {
                popular = fresh
                if (tab == Tab.POPULAR) showTab(Tab.POPULAR)
            }
        }, "radio-list").apply { isDaemon = true }.start()
    }

    override fun onStart() {
        super.onStart()
        RadioPlayer.addListener(listener)
    }

    override fun onStop() {
        RadioPlayer.removeListener(listener)
        super.onStop()
    }

    // ---- Now playing --------------------------------------------------------------------------------

    private fun nowPlaying(innerDp: Int): View {
        // Controls: previous, play and next in a row that always fits the panel; the heart sits in the corner.
        val play = (innerDp * 0.30f).toInt().coerceIn(56, 76)
        val side = (play * 0.76f).toInt()
        val gap = ((innerDp - play - 2 * side) / 2 - 4).coerceIn(8, 24)
        val artDp = (innerDp * 0.52f).toInt().coerceIn(72, maxArtDp)
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(18), dp(18), dp(18))
            artImage = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                clipToOutline = true
                background = CarUi.rounded(Color.TRANSPARENT, dp(24))
            }
            artInitials = CarUi.text(context, "FM", artDp / 3.2f, Color.WHITE, bold = true).apply { gravity = Gravity.CENTER }
            art = FrameLayout(context).apply {
                addView(artInitials, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                addView(artImage, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                elevation = dp(8).toFloat()
            }
            addView(art, LinearLayout.LayoutParams(dp(artDp), dp(artDp)))
            nowName = CarUi.text(context, Lang.str(context, R.string.car_radio_pick), if (compact) 19f else 22f, CarUi.TEXT, bold = true).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            addView(nowName, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
            nowDetail = CarUi.text(context, "", 13f, CarUi.MUTED).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            addView(nowDetail, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(5) })
            nowState = CarUi.text(context, "", 12f, CarUi.ACCENT, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(5), dp(12), dp(5))
                background = CarUi.rounded(CarUi.ACCENT_SOFT, dp(20))
                maxLines = 1
            }
            addView(nowState, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
            val controls = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                addView(CarUi.skipButton(context, R.drawable.car_ic_prev, side) { RadioPlayer.next(context, -1) })
                playButton = CarUi.playButton(context, R.drawable.car_ic_play, play) { RadioPlayer.toggle(context) }
                addView(playButton, LinearLayout.LayoutParams(dp(play), dp(play)).apply { leftMargin = dp(gap); rightMargin = dp(gap) })
                addView(CarUi.skipButton(context, R.drawable.car_ic_next, side) { RadioPlayer.next(context, 1) })
            }
            addView(controls, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18) })
        }
        favButton = CarUi.iconButton(context, R.drawable.car_ic_favorite_border, 44, CarUi.circle(CarUi.GLASS), CarUi.TEXT, 22) { toggleFavorite() }
        return FrameLayout(context).apply {
            background = CarUi.card(context)
            addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(favButton, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END).apply { topMargin = dp(12); rightMargin = dp(12) })
        }
    }

    private fun toggleFavorite() {
        val s = RadioPlayer.station ?: return
        RadioStations.toggleFavorite(context, s)
        render(RadioPlayer.state, s)
        if (tab == Tab.FAVORITES) showTab(Tab.FAVORITES)
    }

    // ---- Station list -------------------------------------------------------------------------------

    private fun stationPanel(): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // Segmented control on glass, like Android Auto's media tabs.
            val segments = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(4), dp(4), dp(4), dp(4))
                background = CarUi.glass(context, 40)
                tabPopular = segment(Lang.str(context, R.string.car_radio_popular)) { showTab(Tab.POPULAR) }
                tabFavorites = segment(Lang.str(context, R.string.car_radio_favorites)) { showTab(Tab.FAVORITES) }
                addView(tabPopular)
                addView(tabFavorites)
            }
            addView(segments)
            addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            addView(CarUi.iconButton(context, R.drawable.car_ic_search, 48, CarUi.circle(CarUi.GLASS), CarUi.TEXT, 24) { openKeyboard() })
            // The time, big, in the top-right corner as on the car Home.
            addView(CarUi.bigClock(context, 40f), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(16) })
        }
        addView(header)
        list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        addView(ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            addView(list)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(12) })
    }

    private fun segment(label: String, onClick: () -> Unit) = CarUi.text(context, label, 17f, CarUi.TEXT, bold = true).apply {
        gravity = Gravity.CENTER
        maxLines = 1
        setPadding(dp(if (compact) 14 else 20), dp(10), dp(if (compact) 14 else 20), dp(10))
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun showTab(t: Tab, results: List<Station>? = null) {
        tab = t
        showing = when (t) {
            Tab.POPULAR -> popular
            Tab.FAVORITES -> RadioStations.favorites(context)
            Tab.SEARCH -> results ?: showing
        }
        for ((view, which) in listOf(tabPopular to Tab.POPULAR, tabFavorites to Tab.FAVORITES)) {
            val on = which == t
            view.background = if (on) CarUi.rounded(CarUi.ACCENT, dp(40)) else null
            view.setTextColor(if (on) CarUi.ON_ACCENT else CarUi.TEXT)
        }
        list.removeAllViews()
        if (t == Tab.SEARCH && searchLabel != null) {
            list.addView(CarUi.text(context, searchLabel!!, 15f, CarUi.MUTED, bold = true).apply { setPadding(dp(6), 0, dp(6), dp(10)) })
        }
        if (showing.isEmpty()) {
            val msg = when (t) {
                Tab.POPULAR -> R.string.car_radio_loading
                Tab.FAVORITES -> R.string.car_radio_no_favorites
                Tab.SEARCH -> R.string.car_radio_no_results
            }
            list.addView(CarUi.text(context, Lang.str(context, msg), 20f, CarUi.MUTED).apply { setPadding(dp(8), dp(20), dp(8), dp(20)) })
            return
        }
        for (s in showing) list.addView(row(s), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
    }

    private fun row(s: Station): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(12), dp(16), dp(12))
        val current = RadioPlayer.station?.id == s.id
        background = CarUi.glass(context, 20, if (current) CarUi.ACCENT_SOFT else CarUi.GLASS)
        isClickable = true
        setOnClickListener {
            RadioPlayer.queue = showing
            RadioPlayer.play(context, s)
        }
        addView(logo(s, 60), LinearLayout.LayoutParams(dp(60), dp(60)))
        val words = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(CarUi.text(context, s.name, 21f, CarUi.TEXT, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            val detail = detail(s)
            if (detail.isNotBlank()) addView(CarUi.text(context, detail, 15f, CarUi.MUTED).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        }
        addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(16) })
        if (current) addView(ImageView(context).apply {
            // The station on air: a sound-wave mark, not a play button (it isn't one).
            setImageResource(R.drawable.car_ic_eq)
            imageTintList = android.content.res.ColorStateList.valueOf(CarUi.ACCENT)
        }, LinearLayout.LayoutParams(dp(30), dp(30)))
    }

    /** The station's logo in a rounded square, its initials on a tint until (or unless) the logo loads. */
    private fun logo(s: Station, sizeDp: Int): View = FrameLayout(context).apply {
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(CarImages.tintFor(s.name), CarUi.SURFACE)).apply {
            cornerRadius = dp(sizeDp / 4).toFloat()
        }
        addView(CarUi.text(context, CarHomePresentation.initials(s.name), (sizeDp / 3).toFloat(), Color.WHITE, bold = true).apply { gravity = Gravity.CENTER },
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val img = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            background = CarUi.rounded(Color.TRANSPARENT, dp(sizeDp / 4))
        }
        addView(img, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        CarImages.load(s.favicon) { bmp -> if (bmp != null) img.setImageBitmap(bmp) }
    }

    private fun detail(s: Station) = listOf(s.tags, if (s.bitrate > 0) "${s.bitrate} kbps" else "").filter { it.isNotBlank() }.joinToString("  ·  ")

    // ---- State --------------------------------------------------------------------------------------

    private fun render(state: RadioPlayer.State, station: Station?) {
        if (!::nowName.isInitialized) return
        val playing = state == RadioPlayer.State.PLAYING || state == RadioPlayer.State.BUFFERING
        nowName.text = station?.name ?: Lang.str(context, R.string.car_radio_pick)
        nowDetail.text = station?.let { detail(it) } ?: ""
        nowState.text = when (state) {
            RadioPlayer.State.PLAYING -> "●  " + Lang.str(context, R.string.car_radio_live_badge)
            RadioPlayer.State.BUFFERING -> Lang.str(context, R.string.car_radio_state_buffering)
            RadioPlayer.State.ERROR -> Lang.str(context, R.string.car_radio_state_error)
            RadioPlayer.State.STOPPED -> Lang.str(context, if (station != null) R.string.car_radio_state_stopped else R.string.car_radio_live)
        }
        nowState.setTextColor(if (state == RadioPlayer.State.ERROR) CarUi.RED else CarUi.ACCENT)
        CarUi.setIcon(playButton, if (playing) R.drawable.car_ic_stop else R.drawable.car_ic_play)
        val fav = station != null && RadioStations.isFavorite(context, station)
        (favButton.getChildAt(0) as? ImageView)?.apply {
            setImageResource(if (fav) R.drawable.car_ic_favorite else R.drawable.car_ic_favorite_border)
            imageTintList = android.content.res.ColorStateList.valueOf(if (fav) CarUi.RED else CarUi.TEXT)
        }
        favButton.visibility = if (station == null) View.INVISIBLE else View.VISIBLE
        val name = station?.name ?: ""
        artInitials.text = CarHomePresentation.initials(name)
        art.background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(CarImages.tintFor(name), CarUi.SURFACE)).apply {
            cornerRadius = dp(24).toFloat()
        }
        if (station?.favicon != shownLogo) {
            shownLogo = station?.favicon
            artImage.setImageDrawable(null)
            setBackdrop(null, if (station != null) CarImages.tintFor(station.name) else CarUi.APP_RADIO[1])
            CarImages.load(station?.favicon) { bmp ->
                if (bmp == null || shownLogo != station?.favicon) return@load
                artImage.setImageBitmap(bmp)
                setBackdrop(bmp, CarImages.tint(bmp))
            }
        }
        // Mark the playing row (only when the station changes, so the list doesn't jump on every state).
        if (station?.id != markedId) {
            markedId = station?.id
            if (tab != Tab.SEARCH || showing.isNotEmpty()) showTab(tab, if (tab == Tab.SEARCH) showing else null)
        }
    }

    /** Blurred logo where Android can blur (12+), and always a glow of the station's colour from the left. */
    private fun setBackdrop(logo: Bitmap?, color: Int) {
        val tint = Color.argb(CarUi.TINT_ALPHA, Color.red(color), Color.green(color), Color.blue(color))
        glow.background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(tint, CarUi.BACKGROUND, CarUi.BACKGROUND))
        if (logo != null && Build.VERSION.SDK_INT >= 31) {
            blur.setImageBitmap(logo)
            blur.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(90f, 90f, android.graphics.Shader.TileMode.CLAMP))
            blur.visibility = View.VISIBLE
        } else {
            blur.setImageDrawable(null)
            blur.visibility = View.GONE
        }
    }

    // ---- Search -------------------------------------------------------------------------------------

    private fun openKeyboard() {
        if (keyboard != null) return
        val kb = CarKeyboard(context, onClose = { closeKeyboard() }, onVoice = {
            closeKeyboard()
            CarVoice(context, root, logger) { said -> searchStations(said.trim()) }.start()
        }) { query ->
            closeKeyboard()
            searchStations(query)
        }
        keyboard = kb.view
        root.addView(kb.view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun searchStations(query: String) {
        if (query.isBlank()) return
        searchLabel = Lang.str(context, R.string.car_radio_results_for, query.trim())
        showTab(Tab.SEARCH, emptyList())
        list.removeAllViews()
        list.addView(CarUi.text(context, Lang.str(context, R.string.car_radio_searching), 18f, CarUi.MUTED).apply { setPadding(dp(8), dp(20), dp(8), dp(20)) })
        Thread({
            val found = RadioStations.search(query, logger)
            main.post { showTab(Tab.SEARCH, found) }
        }, "radio-search").apply { isDaemon = true }.start()
    }

    private fun closeKeyboard() {
        keyboard?.let { root.removeView(it) }
        keyboard = null
    }
}
