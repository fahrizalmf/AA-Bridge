package dev.caraalink.video

import android.app.Presentation
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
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
 * The car's home screen, laid out like Android Auto's: the rail on the left, a greeting and the apps
 * (Android Auto, YouTube, Radio) as big round icons, and a see-through "now playing" card for the radio.
 */
class CarHomePresentation(
    context: Context,
    display: Display,
    private val onOpenAa: () -> Unit,
    private val onOpenYouTube: () -> Unit,
    private val onOpenRadio: () -> Unit,
) : Presentation(context, display) {

    private lateinit var artwork: FrameLayout
    private lateinit var artImage: ImageView
    private lateinit var artInitials: TextView
    private lateinit var stationName: TextView
    private lateinit var stationState: TextView
    private lateinit var playIcon: FrameLayout
    private lateinit var backdrop: View
    private var shownLogo: String? = null

    private val listener = RadioPlayer.Listener { state, station -> render(state, station) }

    private fun dp(v: Int) = CarUi.dp(context, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        backdrop = View(context)
        tintBackdrop(CarUi.APP_AA[1])
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(40), dp(28), dp(36), dp(28))
            addView(apps(), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.58f))
            addView(nowPlaying(), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.42f).apply { leftMargin = dp(28) })
        }
        val rail = CarUi.rail(context, CarUi.Rail.HOME, onHome = {}, onAa = onOpenAa, onYouTube = onOpenYouTube, onRadio = onOpenRadio)
        setContentView(CarUi.withRail(context, rail, content, backdrop))
    }

    override fun onStart() {
        super.onStart()
        RadioPlayer.addListener(listener)
    }

    override fun onStop() {
        RadioPlayer.removeListener(listener)
        super.onStop()
    }

    private fun apps(): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        addView(CarUi.text(context, greeting(), 34f, CarUi.TEXT, bold = true))
        addView(CarUi.text(context, SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(Date()), 18f, CarUi.MUTED),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            for ((i, app) in listOf(
                CarUi.appIcon(context, R.drawable.car_ic_car, CarUi.APP_AA, context.getString(R.string.car_tile_aa), onOpenAa),
                CarUi.appIcon(context, R.drawable.car_ic_video, CarUi.APP_VIDEO, context.getString(R.string.car_tile_youtube), onOpenYouTube),
                CarUi.appIcon(context, R.drawable.car_ic_radio, CarUi.APP_RADIO, context.getString(R.string.car_tile_radio), onOpenRadio),
            ).withIndex()) {
                addView(app, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (i > 0) leftMargin = dp(44)
                })
            }
        }
        addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(40) })
    }

    private fun greeting(): String = context.getString(
        when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
            in 4..10 -> R.string.car_greeting_morning
            in 11..14 -> R.string.car_greeting_afternoon
            in 15..17 -> R.string.car_greeting_late_afternoon
            else -> R.string.car_greeting_evening
        },
    )

    /** Glass card: the radio's station, state and controls; tapping the card opens the radio. */
    private fun nowPlaying(): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(28), dp(24), dp(28), dp(24))
        background = CarUi.glass(context, 32)
        isClickable = true
        setOnClickListener { onOpenRadio() }
        addView(CarUi.text(context, context.getString(R.string.car_now_playing).uppercase(), 13f, CarUi.MUTED, bold = true).apply {
            letterSpacing = 0.12f
        })
        artImage = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; background = CarUi.circle(Color.TRANSPARENT) }
        artInitials = CarUi.text(context, "", 34f, Color.WHITE, bold = true).apply { gravity = Gravity.CENTER }
        artwork = FrameLayout(context).apply {
            addView(artInitials, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(artImage, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        addView(artwork, LinearLayout.LayoutParams(dp(120), dp(120)).apply { topMargin = dp(16) })
        stationName = CarUi.text(context, "", 24f, CarUi.TEXT, bold = true).apply { gravity = Gravity.CENTER; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        addView(stationName, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
        stationState = CarUi.text(context, "", 16f, CarUi.MUTED).apply { gravity = Gravity.CENTER }
        addView(stationState, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        val controls = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(CarUi.iconButton(context, R.drawable.car_ic_prev, 60, CarUi.circle(CarUi.GLASS), CarUi.TEXT, 28) { prepareQueue(); RadioPlayer.next(context, -1) })
            playIcon = CarUi.iconButton(context, R.drawable.car_ic_play, 76, CarUi.circle(CarUi.ACCENT), CarUi.ON_ACCENT, 36) { playOrStop() }
            addView(playIcon, LinearLayout.LayoutParams(dp(76), dp(76)).apply { leftMargin = dp(22); rightMargin = dp(22) })
            addView(CarUi.iconButton(context, R.drawable.car_ic_next, 60, CarUi.circle(CarUi.GLASS), CarUi.TEXT, 28) { prepareQueue(); RadioPlayer.next(context, 1) })
        }
        addView(controls, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(20) })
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
        stationState.text = when {
            s == null -> context.getString(R.string.car_radio_pick)
            state == RadioPlayer.State.PLAYING -> context.getString(R.string.car_radio_state_playing)
            state == RadioPlayer.State.BUFFERING -> context.getString(R.string.car_radio_state_buffering)
            state == RadioPlayer.State.ERROR -> context.getString(R.string.car_radio_state_error)
            else -> context.getString(R.string.car_radio_tap_play)
        }
        (playIcon.getChildAt(0) as? ImageView)?.setImageResource(if (playing) R.drawable.car_ic_stop else R.drawable.car_ic_play)
        val name = s?.name ?: ""
        artInitials.text = initials(name)
        artwork.background = CarUi.circle(intArrayOf(CarImages.tintFor(name), CarUi.BACKGROUND))
        if (s?.favicon != shownLogo) {
            shownLogo = s?.favicon
            artImage.setImageDrawable(null)
            tintBackdrop(if (s != null) CarImages.tintFor(s.name) else CarUi.APP_AA[1])
            CarImages.load(s?.favicon) { bmp ->
                if (bmp == null || shownLogo != s?.favicon) return@load
                artImage.setImageBitmap(bmp)
                tintBackdrop(CarImages.tint(bmp))
            }
        }
    }

    /** A soft glow of [color] from the right, over the near-black screen. */
    private fun tintBackdrop(color: Int) {
        val glow = Color.argb(110, Color.red(color), Color.green(color), Color.blue(color))
        backdrop.background = GradientDrawable(GradientDrawable.Orientation.TR_BL, intArrayOf(glow, Color.parseColor("#000B0D10"), CarUi.BACKGROUND))
    }

    companion object {
        fun initials(name: String): String =
            name.split(' ', '-', '.').filter { it.isNotBlank() && it.first().isLetterOrDigit() }.take(2)
                .joinToString("") { it.first().uppercase() }.ifEmpty { "FM" }
    }
}
