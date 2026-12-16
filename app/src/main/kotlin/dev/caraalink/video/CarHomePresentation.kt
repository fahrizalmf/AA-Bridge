package dev.caraalink.video

import android.app.Presentation
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.caraalink.R
import dev.caraalink.radio.RadioPlayer
import dev.caraalink.radio.RadioStations
import dev.caraalink.radio.Station
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * The car's home screen, laid out like Android Auto's: the rail on the left, a greeting with today's date
 * and odd-even plate day, the apps (Android Auto, YouTube, Radio) as round icons, and a media card for the
 * radio tinted by the station's colour. Sized for the car display's ~540 dp height and its actual width.
 */
class CarHomePresentation(
    context: Context,
    display: Display,
    private val onOpenAa: () -> Unit,
    private val onOpenYouTube: () -> Unit,
    private val onOpenRadio: () -> Unit,
) : Presentation(context, display) {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var greeting: TextView
    private lateinit var date: TextView
    private lateinit var oddEven: TextView
    private lateinit var card: LinearLayout
    private lateinit var art: FrameLayout
    private lateinit var artImage: ImageView
    private lateinit var artInitials: TextView
    private lateinit var stationName: TextView
    private lateinit var stationDetail: TextView
    private lateinit var stationState: TextView
    private lateinit var equalizer: CarEqualizer
    private lateinit var playButton: FrameLayout
    private lateinit var backdrop: View
    private var shownLogo: String? = "\u0000"
    private var compact = false

    private val listener = RadioPlayer.Listener { state, station -> render(state, station) }

    /** Date, greeting and odd-even move on by themselves (midnight, morning to afternoon). */
    private val clockTick = object : Runnable {
        override fun run() {
            updateDay()
            main.postDelayed(this, 60_000)
        }
    }

    private fun dp(v: Int) = CarUi.dp(context, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val widthDp = CarUi.screenWidthDp(context)
        compact = widthDp < 860
        val contentDp = widthDp - CarUi.RAIL_DP - 60
        backdrop = View(context)
        tintBackdrop(CarUi.APP_AA[1])
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(32), dp(24), dp(28), dp(24))
            addView(apps((contentDp * 0.54f).toInt()), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.54f))
            addView(nowPlaying(), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.46f).apply { leftMargin = dp(20) })
        }
        val rail = CarUi.rail(context, CarUi.Rail.HOME, onHome = {}, onAa = onOpenAa, onYouTube = onOpenYouTube, onRadio = onOpenRadio)
        setContentView(CarUi.withRail(context, rail, content, backdrop))
        updateDay()
    }

    override fun onStart() {
        super.onStart()
        RadioPlayer.addListener(listener)
        main.postDelayed(clockTick, 60_000)
    }

    override fun onStop() {
        main.removeCallbacks(clockTick)
        RadioPlayer.removeListener(listener)
        super.onStop()
    }

    // ---- Left: greeting, date, odd-even, apps -------------------------------------------------------

    private fun apps(columnDp: Int): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        greeting = CarUi.text(context, "", if (compact) 24f else 28f, CarUi.TEXT, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        addView(greeting)
        date = CarUi.text(context, "", 15f, CarUi.MUTED).apply { maxLines = 1 }
        addView(date, wrap().apply { topMargin = dp(6) })
        oddEven = CarUi.text(context, "", 15f, CarUi.TEXT, bold = true).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(7), dp(16), dp(7))
        }
        addView(oddEven, wrap().apply { topMargin = dp(14) })
        val gap = if (compact) 16 else 26
        val iconDp = ((columnDp - 2 * gap) / 3 - 8).coerceIn(64, 88)
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            listOf(
                CarUi.appIcon(context, R.drawable.car_ic_car, CarUi.APP_AA, context.getString(R.string.car_tile_aa), iconDp, onOpenAa),
                CarUi.appIcon(context, R.drawable.car_ic_video, CarUi.APP_VIDEO, context.getString(R.string.car_tile_youtube), iconDp, onOpenYouTube),
                CarUi.appIcon(context, R.drawable.car_ic_radio, CarUi.APP_RADIO, context.getString(R.string.car_tile_radio), iconDp, onOpenRadio),
            ).forEachIndexed { i, app ->
                addView(app, wrap().apply { if (i > 0) leftMargin = dp(gap) })
            }
        }
        addView(row, wrap().apply { topMargin = dp(if (compact) 22 else 30) })
    }

    private fun updateDay() {
        if (!::greeting.isInitialized) return
        val now = Calendar.getInstance()
        greeting.text = greetingText(
            context.getString(
                when (now.get(Calendar.HOUR_OF_DAY)) {
                    in 4..10 -> R.string.car_greeting_morning
                    in 11..14 -> R.string.car_greeting_afternoon
                    in 15..17 -> R.string.car_greeting_late_afternoon
                    else -> R.string.car_greeting_evening
                },
            ),
            dev.caraalink.settings.AppSettings.greetingName(context),
        )
        // Indonesian like the greeting and the odd-even line, whatever the phone's language.
        date.text = SimpleDateFormat("EEEE, d MMMM", Locale.forLanguageTag("id-ID")).format(Date())
        val odd = OddEven.today(now)
        oddEven.text = context.getString(R.string.car_odd_even_today, context.getString(if (odd) R.string.car_odd else R.string.car_even))
        val color = if (odd) CarUi.AMBER else CarUi.ACCENT
        oddEven.setTextColor(color)
        oddEven.background = CarUi.rounded(Color.argb(46, Color.red(color), Color.green(color), Color.blue(color)), dp(40), Color.argb(110, Color.red(color), Color.green(color), Color.blue(color)), dp(1))
    }

    // ---- Right: the media card ----------------------------------------------------------------------

    /** Android Auto style media card: station art and name, live state, and the three controls. */
    private fun nowPlaying(): View {
        card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(20))
            isClickable = true
            setOnClickListener { onOpenRadio() }
        }
        tintCard(CarUi.APP_RADIO[1])
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(CarUi.text(context, context.getString(R.string.car_now_playing).uppercase(), 12f, CarUi.MUTED, bold = true).apply {
                letterSpacing = 0.14f
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            equalizer = CarEqualizer(context, CarUi.ACCENT)
            addView(equalizer, LinearLayout.LayoutParams(dp(18), dp(16)))
        }
        card.addView(header)

        val artDp = if (compact) 72 else 92
        artImage = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            background = CarUi.rounded(Color.TRANSPARENT, dp(20))
        }
        artInitials = CarUi.text(context, "FM", if (compact) 24f else 30f, Color.WHITE, bold = true).apply { gravity = Gravity.CENTER }
        art = FrameLayout(context).apply {
            addView(artInitials, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(artImage, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            elevation = dp(6).toFloat()
        }
        val info = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            stationName = CarUi.text(context, "", if (compact) 17f else 20f, CarUi.TEXT, bold = true).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            addView(stationName)
            stationDetail = CarUi.text(context, "", 13f, CarUi.MUTED).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
            addView(stationDetail, wrap().apply { topMargin = dp(4) })
            stationState = CarUi.text(context, "", 12f, CarUi.ACCENT, bold = true).apply {
                setPadding(dp(10), dp(4), dp(10), dp(4))
                background = CarUi.rounded(CarUi.ACCENT_SOFT, dp(20))
                maxLines = 1
            }
            addView(stationState, wrap().apply { topMargin = dp(10) })
        }
        card.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(art, LinearLayout.LayoutParams(dp(artDp), dp(artDp)))
            addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(16) })
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) })

        val side = if (compact) 46 else 52
        val play = if (compact) 58 else 66
        val gap = if (compact) 14 else 22
        val controls = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(CarUi.iconButton(context, R.drawable.car_ic_prev, side, CarUi.circle(CarUi.GLASS), CarUi.TEXT, side / 2) { prepareQueue(); RadioPlayer.next(context, -1) })
            playButton = CarUi.iconButton(context, R.drawable.car_ic_play, play, CarUi.circle(CarUi.ACCENT), CarUi.ON_ACCENT, play / 2) { playOrStop() }
            addView(playButton, LinearLayout.LayoutParams(dp(play), dp(play)).apply { leftMargin = dp(gap); rightMargin = dp(gap) })
            addView(CarUi.iconButton(context, R.drawable.car_ic_next, side, CarUi.circle(CarUi.GLASS), CarUi.TEXT, side / 2) { prepareQueue(); RadioPlayer.next(context, 1) })
        }
        card.addView(controls, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18) })
        return card
    }

    /** Next/previous from Home step through favourites, or the cached popular list. */
    private fun prepareQueue() {
        if (RadioPlayer.queue.isNotEmpty()) return
        RadioPlayer.queue = RadioStations.favorites(context).ifEmpty { RadioStations.cached(context) }
    }

    private fun playOrStop() {
        val playing = RadioPlayer.state == RadioPlayer.State.PLAYING || RadioPlayer.state == RadioPlayer.State.BUFFERING
        if (playing) return RadioPlayer.stop()
        prepareQueue()
        val s = RadioPlayer.station ?: RadioStations.lastPlayed(context)
        if (s != null) RadioPlayer.play(context, s) else onOpenRadio()
    }

    private fun render(state: RadioPlayer.State, current: Station?) {
        if (!::stationName.isInitialized) return
        val s = current ?: RadioStations.lastPlayed(context)
        val playing = state == RadioPlayer.State.PLAYING || state == RadioPlayer.State.BUFFERING
        stationName.text = s?.name ?: context.getString(R.string.car_tile_radio)
        stationDetail.text = s?.let { detail(it) } ?: context.getString(R.string.car_radio_live)
        stationDetail.visibility = if (stationDetail.text.isNullOrBlank()) View.GONE else View.VISIBLE
        stationState.text = when {
            s == null -> context.getString(R.string.car_radio_pick)
            state == RadioPlayer.State.PLAYING -> "●  " + context.getString(R.string.car_radio_live_badge)
            state == RadioPlayer.State.BUFFERING -> context.getString(R.string.car_radio_state_buffering)
            state == RadioPlayer.State.ERROR -> context.getString(R.string.car_radio_state_error)
            else -> context.getString(R.string.car_radio_tap_play)
        }
        stationState.setTextColor(if (state == RadioPlayer.State.ERROR) CarUi.RED else CarUi.ACCENT)
        equalizer.playing = state == RadioPlayer.State.PLAYING
        (playButton.getChildAt(0) as? ImageView)?.setImageResource(if (playing) R.drawable.car_ic_stop else R.drawable.car_ic_play)
        val name = s?.name ?: ""
        artInitials.text = initials(name)
        art.background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(CarImages.tintFor(name), CarUi.SURFACE)).apply {
            cornerRadius = dp(20).toFloat()
        }
        if (s?.favicon != shownLogo) {
            shownLogo = s?.favicon
            artImage.setImageDrawable(null)
            val base = if (s != null) CarImages.tintFor(s.name) else CarUi.APP_RADIO[1]
            tintBackdrop(base)
            tintCard(base)
            CarImages.load(s?.favicon) { bmp ->
                if (bmp == null || shownLogo != s?.favicon) return@load
                artImage.setImageBitmap(bmp)
                val tint = CarImages.tint(bmp)
                tintBackdrop(tint)
                tintCard(tint)
            }
        }
    }

    private fun detail(s: Station) = listOf(s.tags, if (s.bitrate > 0) "${s.bitrate} kbps" else "").filter { it.isNotBlank() }.joinToString("  ·  ")

    /** The card glows in the station's colour from its top-left, over the glass. */
    private fun tintCard(color: Int) {
        val top = Color.argb(120, Color.red(color), Color.green(color), Color.blue(color))
        card.background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(top, CarUi.GLASS, CarUi.GLASS)).apply {
            cornerRadius = dp(28).toFloat()
            setStroke(dp(1), CarUi.GLASS_EDGE)
        }
    }

    /** A soft glow of [color] from the right, over the near-black screen. */
    private fun tintBackdrop(color: Int) {
        val glow = Color.argb(90, Color.red(color), Color.green(color), Color.blue(color))
        backdrop.background = GradientDrawable(GradientDrawable.Orientation.TR_BL, intArrayOf(glow, Color.parseColor("#000B0D10"), CarUi.BACKGROUND))
    }

    private fun wrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    companion object {
        /** "Selamat pagi, Fahrizal", or just "Selamat pagi" without a name. */
        fun greetingText(greeting: String, name: String) = if (name.isBlank()) greeting else "$greeting, ${name.trim()}"

        fun initials(name: String): String =
            name.split(' ', '-', '.').filter { it.isNotBlank() && it.first().isLetterOrDigit() }.take(2)
                .joinToString("") { it.first().uppercase() }.ifEmpty { "FM" }
    }
}
