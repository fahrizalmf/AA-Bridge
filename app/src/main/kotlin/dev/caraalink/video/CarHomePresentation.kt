package dev.caraalink.video

import android.app.Presentation
import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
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
import androidx.preference.PreferenceManager
import dev.caraalink.R
import dev.caraalink.link.MediaAction
import dev.caraalink.media.NowPlaying
import dev.caraalink.media.PhoneMedia
import dev.caraalink.radio.RadioPlayer
import dev.caraalink.radio.RadioStations
import dev.caraalink.radio.Station
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * The car's home screen, Android Auto style, filling the screen: the greeting with the owner's name, the
 * date and today's odd-even plate day, the apps as big round icons, and a full-height media card. The card
 * follows what's playing: the radio, or a music app on the phone (Spotify, YouTube Music, ... with that
 * app's own icon; see PhoneMedia). The background is the owner's pick (CarBackgrounds), changed here with
 * the palette button or on the phone.
 */
class CarHomePresentation(
    context: Context,
    display: Display,
    private val onOpenAa: () -> Unit,
    private val onOpenYouTube: () -> Unit,
    private val onOpenRadio: () -> Unit,
) : Presentation(context, display) {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var background: FrameLayout
    private lateinit var greetingLine: TextView
    private lateinit var nameLine: TextView
    private lateinit var date: TextView
    private lateinit var oddEven: TextView

    private lateinit var card: FrameLayout
    private lateinit var cardBlur: ImageView
    private lateinit var sourceIcon: ImageView
    private lateinit var sourceLabel: TextView
    private lateinit var equalizer: CarEqualizer
    private lateinit var art: FrameLayout
    private lateinit var artImage: ImageView
    private lateinit var artInitials: TextView
    private lateinit var artIcon: ImageView
    private lateinit var title: TextView
    private lateinit var subtitle: TextView
    private lateinit var state: TextView
    private lateinit var playButton: FrameLayout

    private var tint = CarUi.APP_RADIO[1]
    private var shownArt: String? = "\u0000"
    private var showingPhone = false
    private var heightDp = 540
    private var compact = false

    private val radioListener = RadioPlayer.Listener { _, _ -> render() }
    private val phoneListener = PhoneMedia.Listener { main.post { render() } }
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "car_background" || key == "car_greeting_name") main.post {
            applyBackground()
            updateDay()
        }
    }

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
        heightDp = CarUi.screenHeightDp(context).coerceAtLeast(400)
        compact = widthDp < 860
        val contentDp = widthDp - CarUi.RAIL_DP - 32 - 16
        background = FrameLayout(context)
        // A dashboard of cards, as on Android Auto: greeting and apps on the left, the media card on the right.
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            addView(left((contentDp * 0.55f).toInt()), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.55f))
            addView(nowPlaying((contentDp * 0.45f).toInt()), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.45f).apply { leftMargin = dp(16) })
        }
        val rail = CarUi.rail(context, CarUi.Rail.HOME, onHome = {}, onAa = onOpenAa, onYouTube = onOpenYouTube, onRadio = onOpenRadio)
        setContentView(CarUi.withRail(context, rail, content, background))
        applyBackground()
        updateDay()
    }

    override fun onStart() {
        super.onStart()
        PhoneMedia.start(context)
        PhoneMedia.addListener(phoneListener)
        RadioPlayer.addListener(radioListener)
        PreferenceManager.getDefaultSharedPreferences(context).registerOnSharedPreferenceChangeListener(prefsListener)
        main.postDelayed(clockTick, 60_000)
    }

    override fun onStop() {
        main.removeCallbacks(clockTick)
        PreferenceManager.getDefaultSharedPreferences(context).unregisterOnSharedPreferenceChangeListener(prefsListener)
        RadioPlayer.removeListener(radioListener)
        PhoneMedia.removeListener(phoneListener)
        PhoneMedia.stop()
        super.onStop()
    }

    // ---- Left: greeting, date, odd-even, apps -------------------------------------------------------

    private fun left(columnDp: Int): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        // Greeting card: "Selamat sore," / the name, the date, today's odd-even day, and the background button.
        val greeting = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), dp(24), dp(20), dp(22))
            background = CarUi.card(context)
            val top = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.TOP
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    greetingLine = CarUi.text(context, "", if (compact) 19f else 22f, CarUi.MUTED).apply { maxLines = 1 }
                    nameLine = CarUi.text(context, "", if (compact) 34f else 42f, CarUi.TEXT, bold = true).apply {
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        letterSpacing = -0.015f
                    }
                    addView(greetingLine)
                    addView(nameLine, wrap().apply { topMargin = dp(4) })
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(CarUi.iconButton(context, R.drawable.car_ic_palette, 46, CarUi.circle(CarUi.GLASS), CarUi.TEXT, 22) {
                    CarBackgrounds.next(context)
                    applyBackground()
                })
            }
            addView(top)
            date = CarUi.text(context, "", 17f, CarUi.MUTED).apply { maxLines = 1 }
            addView(date, wrap().apply { topMargin = dp(10) })
            addView(View(context), LinearLayout.LayoutParams(1, 0, 1f))
            oddEven = CarUi.text(context, "", 17f, CarUi.TEXT, bold = true).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(9), dp(18), dp(9))
            }
            addView(oddEven, wrap())
        }
        addView(greeting, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        // Apps card: Android Auto, YouTube, Radio, evenly spaced.
        val iconDp = ((columnDp - 40) / 3 - 24).coerceIn(64, 92)
        val apps = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(16), dp(8), dp(14))
            background = CarUi.card(context)
            listOf(
                CarUi.appIcon(context, R.drawable.car_ic_car, CarUi.APP_AA, context.getString(R.string.car_tile_aa), iconDp, onOpenAa),
                CarUi.appIcon(context, R.drawable.car_ic_video, CarUi.APP_VIDEO, context.getString(R.string.car_tile_youtube), iconDp, onOpenYouTube),
                CarUi.appIcon(context, R.drawable.car_ic_radio, CarUi.APP_RADIO, context.getString(R.string.car_tile_radio), iconDp, onOpenRadio),
            ).forEach { app -> addView(app, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
        }
        addView(apps, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
    }

    private fun updateDay() {
        if (!::greetingLine.isInitialized) return
        val now = Calendar.getInstance()
        val greeting = context.getString(
            when (now.get(Calendar.HOUR_OF_DAY)) {
                in 4..10 -> R.string.car_greeting_morning
                in 11..14 -> R.string.car_greeting_afternoon
                in 15..17 -> R.string.car_greeting_late_afternoon
                else -> R.string.car_greeting_evening
            },
        )
        val name = dev.caraalink.settings.AppSettings.greetingName(context)
        // "Selamat sore," small above "Fahrizal" large; without a name the greeting itself is large.
        if (name.isBlank()) {
            greetingLine.visibility = View.GONE
            nameLine.text = greeting
        } else {
            greetingLine.visibility = View.VISIBLE
            greetingLine.text = "$greeting,"
            nameLine.text = name
        }
        // Indonesian like the greeting and the odd-even line, whatever the phone's language.
        date.text = SimpleDateFormat("EEEE, d MMMM yyyy", Locale.forLanguageTag("id-ID")).format(Date())
        val odd = OddEven.today(now)
        oddEven.text = context.getString(R.string.car_odd_even_today, context.getString(if (odd) R.string.car_odd else R.string.car_even))
        val color = if (odd) CarUi.AMBER else CarUi.ACCENT
        oddEven.setTextColor(color)
        oddEven.background = CarUi.rounded(Color.argb(46, Color.red(color), Color.green(color), Color.blue(color)), dp(40), Color.argb(120, Color.red(color), Color.green(color), Color.blue(color)), dp(1))
    }

    private fun applyBackground() {
        if (!::background.isInitialized) return
        CarBackgrounds.apply(background, CarBackgrounds.current(context), tint)
    }

    // ---- Right: the media card ----------------------------------------------------------------------

    private fun nowPlaying(cardDp: Int): View {
        val innerW = cardDp - 48
        // As much artwork as the height leaves after the text and buttons.
        // Screen padding 32, card padding 42, header 26, title/artist/state ~150, buttons 82: ~330 dp.
        val artDp = (heightDp - 330).coerceIn(96, 230).coerceAtMost((innerW * 0.62f).toInt())
        val side = if (compact) 54 else 62
        val play = if (compact) 70 else 82
        val gap = ((innerW - play - 2 * side) / 2 - 8).coerceIn(10, 34)

        cardBlur = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            alpha = 0.35f
        }
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(20), dp(24), dp(22))
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            sourceIcon = ImageView(context)
            addView(sourceIcon, LinearLayout.LayoutParams(dp(26), dp(26)))
            sourceLabel = CarUi.text(context, "", 14f, CarUi.TEXT, bold = true).apply {
                letterSpacing = 0.12f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            addView(sourceLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(10) })
            equalizer = CarEqualizer(context, CarUi.ACCENT)
            addView(equalizer, LinearLayout.LayoutParams(dp(22), dp(20)))
        }
        column.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        column.addView(View(context), LinearLayout.LayoutParams(1, 0, 1f))

        artImage = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            background = CarUi.rounded(Color.TRANSPARENT, dp(24))
        }
        artInitials = CarUi.text(context, "FM", artDp / 3.4f, Color.WHITE, bold = true).apply { gravity = Gravity.CENTER }
        artIcon = ImageView(context).apply { visibility = View.GONE }
        art = FrameLayout(context).apply {
            addView(artInitials, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(artIcon, FrameLayout.LayoutParams(dp(artDp / 2), dp(artDp / 2), Gravity.CENTER))
            addView(artImage, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            elevation = dp(10).toFloat()
        }
        column.addView(art, LinearLayout.LayoutParams(dp(artDp), dp(artDp)))
        title = CarUi.text(context, "", if (compact) 21f else 26f, CarUi.TEXT, bold = true).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        column.addView(title, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18) })
        subtitle = CarUi.text(context, "", if (compact) 15f else 17f, CarUi.MUTED).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        column.addView(subtitle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        state = CarUi.text(context, "", 13f, CarUi.ACCENT, bold = true).apply {
            setPadding(dp(12), dp(5), dp(12), dp(5))
            background = CarUi.rounded(CarUi.ACCENT_SOFT, dp(20))
            maxLines = 1
        }
        column.addView(state, wrap().apply { topMargin = dp(10) })
        column.addView(View(context), LinearLayout.LayoutParams(1, 0, 1f))
        val controls = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(CarUi.iconButton(context, R.drawable.car_ic_prev, side, CarUi.circle(CarUi.GLASS_STRONG), CarUi.TEXT, side / 2) { act(MediaAction.PREVIOUS) })
            playButton = CarUi.iconButton(context, R.drawable.car_ic_play, play, CarUi.circle(CarUi.ACCENT), CarUi.ON_ACCENT, play / 2) { act(MediaAction.PLAY_PAUSE) }
            addView(playButton, LinearLayout.LayoutParams(dp(play), dp(play)).apply { leftMargin = dp(gap); rightMargin = dp(gap) })
            addView(CarUi.iconButton(context, R.drawable.car_ic_next, side, CarUi.circle(CarUi.GLASS_STRONG), CarUi.TEXT, side / 2) { act(MediaAction.NEXT) })
        }
        column.addView(controls, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        card = FrameLayout(context).apply {
            clipToOutline = true
            isClickable = true
            setOnClickListener { if (!showingPhone) onOpenRadio() }
            addView(cardBlur, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        tintCard(tint)
        return card
    }

    // ---- What's playing -----------------------------------------------------------------------------

    private fun act(action: MediaAction) {
        if (showingPhone) {
            PhoneMedia.control(context, action)
            return
        }
        when (action) {
            MediaAction.NEXT -> { prepareQueue(); RadioPlayer.next(context, 1) }
            MediaAction.PREVIOUS -> { prepareQueue(); RadioPlayer.next(context, -1) }
            MediaAction.PLAY_PAUSE -> {
                if (RadioPlayer.isActive()) return RadioPlayer.stop()
                prepareQueue()
                val s = RadioPlayer.station ?: RadioStations.lastPlayed(context)
                if (s != null) RadioPlayer.play(context, s) else onOpenRadio()
            }
        }
    }

    /** Next/previous from Home step through favourites, or the cached popular list. */
    private fun prepareQueue() {
        if (RadioPlayer.queue.isNotEmpty()) return
        RadioPlayer.queue = RadioStations.favorites(context).ifEmpty { RadioStations.cached(context) }
    }

    /** The radio while it plays; otherwise a music app on the phone; otherwise the radio to start. */
    private fun render() {
        if (!::title.isInitialized) return
        val phone = PhoneMedia.current
        if (!RadioPlayer.isActive() && phone != null) renderPhone(phone) else renderRadio(RadioPlayer.state, RadioPlayer.station)
    }

    private fun renderRadio(radioState: RadioPlayer.State, current: Station?) {
        showingPhone = false
        val s = current ?: RadioStations.lastPlayed(context)
        val active = radioState == RadioPlayer.State.PLAYING || radioState == RadioPlayer.State.BUFFERING
        sourceIcon.setImageResource(R.drawable.car_ic_radio)
        sourceIcon.imageTintList = ColorStateList.valueOf(CarUi.AMBER)
        sourceLabel.text = context.getString(R.string.car_tile_radio).uppercase()
        title.text = s?.name ?: context.getString(R.string.car_tile_radio)
        subtitle.text = s?.let { detail(it) }?.ifBlank { null } ?: context.getString(R.string.car_radio_live)
        state.text = when {
            s == null -> context.getString(R.string.car_radio_pick)
            radioState == RadioPlayer.State.PLAYING -> "●  " + context.getString(R.string.car_radio_live_badge)
            radioState == RadioPlayer.State.BUFFERING -> context.getString(R.string.car_radio_state_buffering)
            radioState == RadioPlayer.State.ERROR -> context.getString(R.string.car_radio_state_error)
            else -> context.getString(R.string.car_radio_tap_play)
        }
        state.setTextColor(if (radioState == RadioPlayer.State.ERROR) CarUi.RED else CarUi.ACCENT)
        equalizer.playing = radioState == RadioPlayer.State.PLAYING
        setPlayIcon(if (active) R.drawable.car_ic_stop else R.drawable.car_ic_play)
        val name = s?.name ?: ""
        artIcon.visibility = View.GONE
        artInitials.visibility = View.VISIBLE
        artInitials.text = initials(name)
        showArt("radio:" + (s?.favicon ?: ""), s?.favicon, null, if (s != null) CarImages.tintFor(s.name) else CarUi.APP_RADIO[1])
    }

    private fun renderPhone(now: NowPlaying) {
        showingPhone = true
        val appName = PhoneMedia.appName(context, now.packageName) ?: context.getString(R.string.car_phone_music)
        val icon = PhoneMedia.appIcon(context, now.packageName)
        if (icon != null) {
            sourceIcon.imageTintList = null
            sourceIcon.setImageDrawable(icon)
        } else {
            sourceIcon.setImageResource(R.drawable.car_ic_music)
            sourceIcon.imageTintList = ColorStateList.valueOf(CarUi.ACCENT)
        }
        sourceLabel.text = appName.uppercase()
        title.text = now.title.ifBlank { context.getString(R.string.car_phone_music_title) }
        subtitle.text = now.artist.ifBlank { appName }
        state.text = context.getString(if (now.playing) R.string.car_phone_playing else R.string.car_phone_paused)
        state.setTextColor(CarUi.ACCENT)
        equalizer.playing = now.playing
        setPlayIcon(if (now.playing) R.drawable.car_ic_pause else R.drawable.car_ic_play)
        // No cover: the app's own icon, large, on a tinted tile.
        artInitials.visibility = View.GONE
        artIcon.visibility = View.VISIBLE
        if (icon != null) {
            artIcon.imageTintList = null
            artIcon.setImageDrawable(icon)
        } else {
            artIcon.setImageResource(R.drawable.car_ic_music)
            artIcon.imageTintList = ColorStateList.valueOf(Color.WHITE)
        }
        val key = "phone:" + (now.packageName ?: "") + ":" + now.title + ":" + (now.artUrl ?: "") + ":" + System.identityHashCode(now.art)
        showArt(key, now.artUrl, now.art, CarImages.tintFor(appName))
    }

    private fun setPlayIcon(res: Int) {
        (playButton.getChildAt(0) as? ImageView)?.setImageResource(res)
    }

    /** Cover art (a bitmap, a URL, or none), and the card and screen tinted to match. */
    private fun showArt(key: String, url: String?, bitmap: android.graphics.Bitmap?, fallback: Int) {
        if (key == shownArt) return
        shownArt = key
        art.background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(fallback, CarUi.SURFACE)).apply {
            cornerRadius = dp(24).toFloat()
        }
        artImage.setImageDrawable(null)
        cardBlur.setImageDrawable(null)
        retint(fallback)
        fun use(bmp: android.graphics.Bitmap) {
            artImage.setImageBitmap(bmp)
            artIcon.visibility = View.GONE
            artInitials.visibility = View.GONE
            // The cover, blurred, fills the card behind the text (Android 12+).
            if (Build.VERSION.SDK_INT >= 31) {
                cardBlur.setImageBitmap(bmp)
                cardBlur.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(60f, 60f, android.graphics.Shader.TileMode.CLAMP))
            }
            retint(CarImages.tint(bmp))
        }
        if (bitmap != null) {
            use(bitmap)
            return
        }
        CarImages.load(url) { bmp -> if (bmp != null && shownArt == key) use(bmp) }
    }

    private fun retint(color: Int) {
        tint = color
        tintCard(color)
        if (CarBackgrounds.current(context) == CarBackgrounds.Preset.AUTO) applyBackground()
    }

    /** The card glows in the colour of what's playing from its top-left, over the glass. */
    private fun tintCard(color: Int) {
        if (!::card.isInitialized) return
        val top = Color.argb(150, Color.red(color), Color.green(color), Color.blue(color))
        // Dynamic colour, as Android Auto's media card: the artwork's colour fading into the dark card.
        card.background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(top, CarUi.CARD, CarUi.CARD)).apply {
            cornerRadius = dp(28).toFloat()
        }
    }

    private fun detail(s: Station) = listOf(s.tags, if (s.bitrate > 0) "${s.bitrate} kbps" else "").filter { it.isNotBlank() }.joinToString("  ·  ")

    private fun wrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    companion object {
        /** "Selamat pagi, Fahrizal", or just "Selamat pagi" without a name. */
        fun greetingText(greeting: String, name: String) = if (name.isBlank()) greeting else "$greeting, ${name.trim()}"

        fun initials(name: String): String =
            name.split(' ', '-', '.').filter { it.isNotBlank() && it.first().isLetterOrDigit() }.take(2)
                .joinToString("") { it.first().uppercase() }.ifEmpty { "FM" }
    }
}
