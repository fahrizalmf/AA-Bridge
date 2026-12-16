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

    private enum class Tab { POPULAR, FAVORITES, SEARCH }

    private val listener = RadioPlayer.Listener { state, station -> main.post { render(state, station) } }

    private fun dp(v: Int) = CarUi.dp(context, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        blur = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0.55f }
        glow = View(context)
        val backdrop = FrameLayout(context).apply {
            addView(glow, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(blur, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            // Darken towards the list so its text stays readable over any logo.
            addView(View(context).apply {
                background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(Color.parseColor("#330B0D10"), Color.parseColor("#D90B0D10")))
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(28), dp(24), dp(28), dp(24))
            addView(nowPlaying(), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.42f))
            addView(stationPanel(), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.58f).apply { leftMargin = dp(24) })
        }
        val rail = CarUi.rail(context, CarUi.Rail.RADIO, onHome = onHome, onAa = onOpenAa, onYouTube = onOpenYouTube, onRadio = {})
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

    private fun nowPlaying(): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(24), dp(20), dp(24), dp(20))
        background = CarUi.glass(context, 32)
        artImage = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            background = CarUi.rounded(Color.TRANSPARENT, dp(28))
        }
        artInitials = CarUi.text(context, "FM", 54f, Color.WHITE, bold = true).apply { gravity = Gravity.CENTER }
        art = FrameLayout(context).apply {
            addView(artInitials, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(artImage, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        addView(art, LinearLayout.LayoutParams(dp(172), dp(172)))
        nowName = CarUi.text(context, context.getString(R.string.car_radio_pick), 28f, CarUi.TEXT, bold = true).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        addView(nowName, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18) })
        nowDetail = CarUi.text(context, "", 15f, CarUi.MUTED).apply { gravity = Gravity.CENTER; maxLines = 1 }
        addView(nowDetail, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        nowState = CarUi.text(context, "", 14f, CarUi.ACCENT, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(6), dp(14), dp(6))
            background = CarUi.rounded(CarUi.ACCENT_SOFT, dp(20))
        }
        addView(nowState, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        val controls = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            favButton = CarUi.iconButton(context, R.drawable.car_ic_favorite_border, 60, CarUi.circle(CarUi.GLASS), CarUi.TEXT, 28) { toggleFavorite() }
            addView(favButton)
            addView(CarUi.iconButton(context, R.drawable.car_ic_prev, 68, CarUi.circle(CarUi.GLASS), CarUi.TEXT, 32) { RadioPlayer.next(context, -1) },
                LinearLayout.LayoutParams(dp(68), dp(68)).apply { leftMargin = dp(16) })
            playButton = CarUi.iconButton(context, R.drawable.car_ic_play, 92, CarUi.circle(CarUi.ACCENT), CarUi.ON_ACCENT, 44) { RadioPlayer.toggle(context) }
            addView(playButton, LinearLayout.LayoutParams(dp(92), dp(92)).apply { leftMargin = dp(16); rightMargin = dp(16) })
            addView(CarUi.iconButton(context, R.drawable.car_ic_next, 68, CarUi.circle(CarUi.GLASS), CarUi.TEXT, 32) { RadioPlayer.next(context, 1) })
        }
        addView(controls, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(20) })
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
                setPadding(dp(5), dp(5), dp(5), dp(5))
                background = CarUi.glass(context, 40)
                tabPopular = segment(context.getString(R.string.car_radio_popular)) { showTab(Tab.POPULAR) }
                tabFavorites = segment(context.getString(R.string.car_radio_favorites)) { showTab(Tab.FAVORITES) }
                addView(tabPopular)
                addView(tabFavorites)
            }
            addView(segments)
            addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            addView(CarUi.iconButton(context, R.drawable.car_ic_search, 60, CarUi.circle(CarUi.GLASS), CarUi.TEXT, 28) { openKeyboard() })
        }
        addView(header)
        list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        addView(ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            addView(list)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(14) })
    }

    private fun segment(label: String, onClick: () -> Unit) = CarUi.text(context, label, 17f, CarUi.TEXT, bold = true).apply {
        gravity = Gravity.CENTER
        setPadding(dp(24), dp(12), dp(24), dp(12))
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
            list.addView(CarUi.text(context, context.getString(msg), 18f, CarUi.MUTED).apply { setPadding(dp(8), dp(20), dp(8), dp(20)) })
            return
        }
        for (s in showing) list.addView(row(s), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })
    }

    private fun row(s: Station): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(12), dp(18), dp(12))
        val current = RadioPlayer.station?.id == s.id
        background = CarUi.glass(context, 22, if (current) CarUi.ACCENT_SOFT else CarUi.GLASS)
        isClickable = true
        setOnClickListener {
            RadioPlayer.queue = showing
            RadioPlayer.play(context, s)
        }
        addView(logo(s, 56), LinearLayout.LayoutParams(dp(56), dp(56)))
        val words = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(CarUi.text(context, s.name, 20f, CarUi.TEXT, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            val detail = detail(s)
            if (detail.isNotBlank()) addView(CarUi.text(context, detail, 14f, CarUi.MUTED).apply { maxLines = 1 },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(5) })
        }
        addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(16) })
        if (current) addView(ImageView(context).apply {
            setImageResource(R.drawable.car_ic_play)
            imageTintList = android.content.res.ColorStateList.valueOf(CarUi.ACCENT)
        }, LinearLayout.LayoutParams(dp(28), dp(28)))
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
        nowName.text = station?.name ?: context.getString(R.string.car_radio_pick)
        nowDetail.text = station?.let { detail(it) } ?: ""
        nowState.text = when (state) {
            RadioPlayer.State.PLAYING -> context.getString(R.string.car_radio_state_playing)
            RadioPlayer.State.BUFFERING -> context.getString(R.string.car_radio_state_buffering)
            RadioPlayer.State.ERROR -> context.getString(R.string.car_radio_state_error)
            RadioPlayer.State.STOPPED -> context.getString(if (station != null) R.string.car_radio_state_stopped else R.string.car_radio_live)
        }
        nowState.setTextColor(if (state == RadioPlayer.State.ERROR) CarUi.RED else CarUi.ACCENT)
        (playButton.getChildAt(0) as? ImageView)?.setImageResource(if (playing) R.drawable.car_ic_stop else R.drawable.car_ic_play)
        val fav = station != null && RadioStations.isFavorite(context, station)
        (favButton.getChildAt(0) as? ImageView)?.apply {
            setImageResource(if (fav) R.drawable.car_ic_favorite else R.drawable.car_ic_favorite_border)
            imageTintList = android.content.res.ColorStateList.valueOf(if (fav) CarUi.RED else CarUi.TEXT)
        }
        favButton.visibility = if (station == null) View.INVISIBLE else View.VISIBLE
        val name = station?.name ?: ""
        artInitials.text = CarHomePresentation.initials(name)
        art.background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(CarImages.tintFor(name), CarUi.SURFACE)).apply {
            cornerRadius = dp(28).toFloat()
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
        val tint = Color.argb(150, Color.red(color), Color.green(color), Color.blue(color))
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
        val kb = CarKeyboard(context, onClose = { closeKeyboard() }) { query ->
            closeKeyboard()
            if (query.isBlank()) return@CarKeyboard
            searchLabel = context.getString(R.string.car_radio_results_for, query.trim())
            showTab(Tab.SEARCH, emptyList())
            list.removeAllViews()
            list.addView(CarUi.text(context, context.getString(R.string.car_radio_searching), 18f, CarUi.MUTED).apply { setPadding(dp(8), dp(20), dp(8), dp(20)) })
            Thread({
                val found = RadioStations.search(query, logger)
                main.post { showTab(Tab.SEARCH, found) }
            }, "radio-search").apply { isDaemon = true }.start()
        }
        keyboard = kb.view
        root.addView(kb.view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun closeKeyboard() {
        keyboard?.let { root.removeView(it) }
        keyboard = null
    }
}
