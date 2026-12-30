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
import dev.caraalink.settings.Lang

/**
 * The car's home screen, like an electric car's: the greeting with the owner's name, the date and today's
 * odd-even plate day over the wallpaper, then a row of glass widgets (navigation, what's playing, quick
 * shortcuts, the weather) and the dock with the voice button. The music widget follows what's playing: the radio, or a music app on the phone (Spotify, YouTube Music, ... with that
 * app's own icon; see PhoneMedia). The background is the owner's pick (CarBackgrounds), changed here with
 * the palette button or on the phone.
 */
class CarHomePresentation(
    context: Context,
    display: Display,
    private val onOpenAa: () -> Unit,
    private val onOpenYouTube: () -> Unit,
    private val onOpenRadio: () -> Unit,
    /** What was said to the dock's voice button: open YouTube on its search results. */
    private val onSearchYouTube: (String) -> Unit = {},
    /** Netflix's website on the car screen (a shortcut). */
    private val onOpenNetflix: () -> Unit = {},
    /** Show today's odd-even plate day in a popup that only OK closes (once per connection). */
    private val showOddEvenPopup: Boolean = false,
    /** OK pressed on that popup. */
    private val onOddEvenOk: () -> Unit = {},
) : Presentation(context, display) {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private var voice: CarVoice? = null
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
        background = FrameLayout(context)
        // As on an electric car's home screen: the greeting over the wallpaper, then a row of glass widgets
        // (navigation, what's playing, quick shortcuts, the weather), and the dock below.
        val rowDp = widthDp - 32 - 3 * GAP
        val widgetsDp = heightDp - CarUi.DOCK_DP - 12 - HEADER_DP - 14 - 12
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            addView(header(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(HEADER_DP)))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(navCard(), weight(0.17f, first = true))
                addView(nowPlaying((rowDp * 0.40f).toInt(), widgetsDp), weight(0.40f))
                addView(shortcuts(), weight(0.22f))
                addView(weatherCard(), weight(0.21f))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(14) })
        }
        val dock = CarUi.rail(context, CarUi.Rail.HOME, onHome = {}, onAa = onOpenAa, onYouTube = onOpenYouTube, onRadio = onOpenRadio,
            onVoice = { startVoice() }, onPalette = { nextBackground() })
        root = CarUi.withRail(context, dock, content, background)
        setContentView(root)
        applyBackground()
        updateDay()
        if (showOddEvenPopup) root.addView(oddEvenPopup(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    /**
     * "Hari ini plat GANJIL": today's odd-even plate day as soon as the car connects, over a dimmed screen.
     * Only the OK button closes it (touching around it does nothing), so it is always seen.
     */
    private fun oddEvenPopup(): View {
        val now = Calendar.getInstance()
        val odd = OddEven.today(now)
        val color = if (odd) CarUi.AMBER else CarUi.ACCENT
        val word = Lang.str(context, if (odd) R.string.car_odd else R.string.car_even)
        lateinit var overlay: FrameLayout
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = CarUi.card(context, 32, CarUi.SHEET)
            elevation = dp(16).toFloat()
            setPadding(dp(36), dp(28), dp(36), dp(26))
            // The date as a big number in the day's colour.
            addView(CarUi.text(context, now.get(Calendar.DAY_OF_MONTH).toString(), 52f, color, bold = true).apply {
                typeface = CarUi.clockFont(context)
                gravity = Gravity.CENTER
                includeFontPadding = false
                background = CarUi.circle(Color.argb(if (CarUi.dark) 46 else 30, Color.red(color), Color.green(color), Color.blue(color)))
            }, LinearLayout.LayoutParams(dp(104), dp(104)))
            addView(CarUi.text(context, Lang.str(context, R.string.car_oe_popup_title, word), 30f, CarUi.TEXT, bold = true).apply { gravity = Gravity.CENTER },
                wrap().apply { topMargin = dp(18) })
            addView(CarUi.text(context, SimpleDateFormat("EEEE, d MMMM yyyy", Lang.effective(context)).format(Date()), 17f, CarUi.MUTED).apply { gravity = Gravity.CENTER },
                wrap().apply { topMargin = dp(6) })
            addView(CarUi.text(context, Lang.str(context, R.string.car_oe_popup_body, word), 15f, CarUi.MUTED).apply {
                gravity = Gravity.CENTER
                maxWidth = dp(420)
            }, wrap().apply { topMargin = dp(10) })
            addView(CarUi.text(context, Lang.str(context, R.string.car_oe_popup_ok), 20f, CarUi.ON_ACCENT, bold = true).apply {
                gravity = Gravity.CENTER
                background = CarUi.rounded(CarUi.ACCENT, dp(32))
                isClickable = true
                CarUi.pressable(this)
                setOnClickListener {
                    (overlay.parent as? ViewGroup)?.removeView(overlay)
                    onOddEvenOk()
                }
            }, LinearLayout.LayoutParams(dp(240), dp(64)).apply { topMargin = dp(24) })
        }
        overlay = FrameLayout(context).apply {
            setBackgroundColor(CarUi.SCRIM)
            // Swallows touches around the card: only OK closes it.
            isClickable = true
            addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }
        return overlay
    }

    private fun weight(w: Float, first: Boolean = false) =
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, w).apply { if (!first) leftMargin = dp(GAP) }

    private fun nextBackground() {
        CarBackgrounds.next(context)
        applyBackground()
    }

    /** Voice button: say what to watch; YouTube opens on the results. */
    private fun startVoice() {
        val v = voice ?: CarVoice(context, root, dev.caraalink.diagnostics.DiagnosticLogger(context, "car")) { said ->
            if (said.isNotBlank()) onSearchYouTube(said.trim())
        }.also { voice = it }
        v.start()
    }

    override fun onStart() {
        super.onStart()
        PhoneMedia.start(context)
        PhoneMedia.addListener(phoneListener)
        RadioPlayer.addListener(radioListener)
        PreferenceManager.getDefaultSharedPreferences(context).registerOnSharedPreferenceChangeListener(prefsListener)
        main.postDelayed(clockTick, 60_000)
        refreshWeather()
    }

    override fun onStop() {
        voice?.close()
        main.removeCallbacks(clockTick)
        PreferenceManager.getDefaultSharedPreferences(context).unregisterOnSharedPreferenceChangeListener(prefsListener)
        RadioPlayer.removeListener(radioListener)
        PhoneMedia.removeListener(phoneListener)
        PhoneMedia.stop()
        super.onStop()
    }

    // ---- Greeting over the wallpaper ----------------------------------------------------------------

    /** The greeting on the left, the time large in the top-right corner. */
    private fun header(): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(greeting(), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        addView(CarUi.bigClock(context, if (compact) 54f else 66f), wrap().apply { leftMargin = dp(16); rightMargin = dp(4) })
    }

    private fun greeting(): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(6), 0, 0, 0)
        // "Selamat siang, Fahrizal" large; the date and today's odd-even day under it.
        val line = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            greetingLine = CarUi.text(context, "", if (compact) 24f else 28f, CarUi.MUTED).apply { maxLines = 1 }
            nameLine = CarUi.text(context, "", if (compact) 24f else 28f, CarUi.TEXT, bold = true).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            addView(greetingLine)
            addView(nameLine, wrap().apply { leftMargin = dp(8) })
        }
        addView(line)
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            date = CarUi.text(context, "", 16f, CarUi.MUTED).apply { maxLines = 1 }
            addView(date)
            oddEven = CarUi.text(context, "", 14f, CarUi.TEXT, bold = true).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(4), dp(12), dp(4))
            }
            addView(oddEven, wrap().apply { leftMargin = dp(12) })
        }, wrap().apply { topMargin = dp(6) })
    }

    private fun updateDay() {
        if (!::greetingLine.isInitialized) return
        val now = Calendar.getInstance()
        val greeting = Lang.str(context, 
            when (now.get(Calendar.HOUR_OF_DAY)) {
                in 4..10 -> R.string.car_greeting_morning
                in 11..14 -> R.string.car_greeting_afternoon
                in 15..17 -> R.string.car_greeting_late_afternoon
                else -> R.string.car_greeting_evening
            },
        )
        val name = dev.caraalink.settings.AppSettings.greetingName(context)
        // "Selamat sore," then "Fahrizal" in bold; without a name the greeting alone, in bold.
        if (name.isBlank()) {
            greetingLine.visibility = View.GONE
            nameLine.text = greeting
        } else {
            greetingLine.visibility = View.VISIBLE
            greetingLine.text = "$greeting,"
            nameLine.text = name
        }
        // The weather is looked at again every 30 minutes (it is cached that long).
        if (::weatherTemp.isInitialized && now.get(Calendar.MINUTE) % 30 == 0) refreshWeather()
        // Indonesian like the greeting and the odd-even line, whatever the phone's language.
        date.text = SimpleDateFormat("EEEE, d MMMM yyyy", Lang.effective(context)).format(Date())
        val odd = OddEven.today(now)
        oddEven.text = Lang.str(context, R.string.car_odd_even_today, Lang.str(context, if (odd) R.string.car_odd else R.string.car_even))
        val color = if (odd) CarUi.AMBER else CarUi.ACCENT
        oddEven.setTextColor(color)
        val fill = if (CarUi.dark) 46 else 28
        oddEven.background = CarUi.rounded(Color.argb(fill, Color.red(color), Color.green(color), Color.blue(color)), dp(40), Color.argb(120, Color.red(color), Color.green(color), Color.blue(color)), dp(1))
    }

    // ---- Widgets ------------------------------------------------------------------------------------

    private fun glassCard(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = CarUi.card(context, 26)
        setPadding(dp(16), dp(16), dp(16), dp(16))
    }

    /** A rounded-square app icon in its own colours, as in a launcher. */
    private fun appSquare(icon: Int, colors: IntArray, sizeDp: Int): View = FrameLayout(context).apply {
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply { cornerRadius = dp(sizeDp * 30 / 100).toFloat() }
        addView(ImageView(context).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
        }, FrameLayout.LayoutParams(dp(sizeDp * 52 / 100), dp(sizeDp * 52 / 100), Gravity.CENTER))
    }

    /** The navigation picture: a bit of map with a route, the car's position and the destination. */
    private fun mapTile(): View = ImageView(context).apply {
        setImageResource(R.drawable.car_nav_tile)
        elevation = dp(3).toFloat()
    }

    /** Navigation: opens Android Auto (Google Maps, Waze, ...). */
    private fun navCard(): View = glassCard().apply {
        isClickable = true
        setOnClickListener { onOpenAa() }
        CarUi.pressable(this)
        addView(mapTile(), LinearLayout.LayoutParams(dp(58), dp(58)))
        addView(View(context), LinearLayout.LayoutParams(1, 0, 1f))
        addView(CarUi.text(context, Lang.str(context, R.string.car_widget_nav), if (compact) 17f else 19f, CarUi.TEXT, bold = true).apply { maxLines = 1 })
        addView(CarUi.text(context, Lang.str(context, R.string.car_widget_nav_open), 13f, CarUi.TEXT, bold = true).apply {
            maxLines = 1
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = CarUi.rounded(CarUi.GLASS_STRONG, dp(16))
        }, wrap().apply { topMargin = dp(10) })
    }

    /** Quick shortcuts: the car apps and the background, as coloured squares with their names. */
    private fun shortcuts(): View = glassCard().apply {
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(ImageView(context).apply {
                setImageResource(R.drawable.car_ic_bolt)
                imageTintList = ColorStateList.valueOf(CarUi.ACCENT)
            }, LinearLayout.LayoutParams(dp(18), dp(18)))
            addView(CarUi.text(context, Lang.str(context, R.string.car_widget_shortcuts), 14f, CarUi.TEXT, bold = true).apply { maxLines = 1 },
                wrap().apply { leftMargin = dp(6) })
        })
        val size = if (compact) 46 else 54
        val items = listOf(
            Triple(R.drawable.car_nav_tile, CarUi.APP_AA, R.string.car_widget_nav) to onOpenAa,
            Triple(R.drawable.car_ic_video, CarUi.APP_VIDEO, R.string.car_tile_youtube) to onOpenYouTube,
            Triple(R.drawable.car_ic_radio, CarUi.APP_RADIO, R.string.car_tile_radio) to onOpenRadio,
            // Netflix took the wallpaper's place (the wallpaper still changes from the dock or the phone).
            Triple(R.drawable.car_ic_movie, intArrayOf(Color.parseColor("#E50914"), Color.parseColor("#7A0A10")), R.string.car_tile_netflix) to onOpenNetflix,
        )
        for (row in items.chunked(2)) {
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                for ((spec, action) in row) {
                    val (icon, colors, label) = spec
                    addView(LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER
                        isClickable = true
                        setOnClickListener { action() }
                        CarUi.pressable(this)
                        addView(if (icon == R.drawable.car_nav_tile) mapTile() else appSquare(icon, colors, size), LinearLayout.LayoutParams(dp(size), dp(size)))
                        addView(CarUi.text(context, Lang.str(context, label), 12f, CarUi.TEXT).apply { maxLines = 1; gravity = Gravity.CENTER },
                            wrap().apply { topMargin = dp(5) })
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(8) })
        }
    }

    // ---- Weather ------------------------------------------------------------------------------------

    private lateinit var weatherIcon: ImageView
    private lateinit var weatherTemp: TextView
    private lateinit var weatherText: TextView
    private lateinit var weatherCity: TextView
    private lateinit var forecast: LinearLayout

    private fun weatherCard(): View = glassCard().apply {
        isClickable = true
        setOnClickListener { refreshWeather() }
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            weatherIcon = ImageView(context).apply { setImageResource(R.drawable.car_ic_w_partly_day); imageTintList = ColorStateList.valueOf(CarUi.MUTED) }
            addView(weatherIcon, LinearLayout.LayoutParams(dp(if (compact) 34 else 40), dp(if (compact) 34 else 40)))
            weatherTemp = CarUi.text(context, "--°", if (compact) 28f else 34f, CarUi.TEXT, bold = true).apply { maxLines = 1 }
            addView(weatherTemp, wrap().apply { leftMargin = dp(8) })
        })
        weatherText = CarUi.text(context, Lang.str(context, R.string.car_widget_weather_wait), 14f, CarUi.TEXT, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        addView(weatherText, wrap().apply { topMargin = dp(4) })
        weatherCity = CarUi.text(context, "", 12f, CarUi.MUTED).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        addView(weatherCity, wrap())
        addView(View(context), LinearLayout.LayoutParams(1, 0, 1f))
        forecast = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        addView(forecast, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun refreshWeather() = CarWeather.get(context) { showWeather(it) }

    private fun showWeather(r: CarWeather.Report?) {
        if (!::weatherTemp.isInitialized) return
        if (r == null) {
            weatherText.text = Lang.str(context, R.string.car_widget_weather_none)
            return
        }
        weatherIcon.setImageResource(CarWeather.icon(r.code, r.isDay))
        weatherIcon.imageTintList = ColorStateList.valueOf(CarWeather.color(r.code, r.isDay))
        weatherTemp.text = "${r.temp}°"
        weatherText.text = Lang.str(context, CarWeather.labelRes(r.code))
        weatherCity.text = r.city.orEmpty()
        forecast.removeAllViews()
        for (d in r.days) {
            forecast.addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                addView(CarUi.text(context, CarWeather.dayName(context, d.dayOfWeek), 11f, CarUi.MUTED).apply { maxLines = 1 })
                addView(ImageView(context).apply {
                    setImageResource(CarWeather.icon(d.code))
                    imageTintList = ColorStateList.valueOf(CarWeather.color(d.code))
                }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { topMargin = dp(3); bottomMargin = dp(3) })
                addView(CarUi.text(context, "${d.max}°", 12f, CarUi.TEXT, bold = true).apply { maxLines = 1 })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    private fun applyBackground() {
        if (!::background.isInitialized) return
        CarBackgrounds.apply(background, CarBackgrounds.current(context), tint)
    }

    // ---- The music widget ---------------------------------------------------------------------------

    /**
     * What's playing: the cover on the left, the app, title and artist beside it, and round previous /
     * play / next buttons along the bottom, the artwork's colour washing over the glass.
     */
    private fun nowPlaying(cardDp: Int, cardHeightDp: Int): View {
        val innerW = cardDp - 36
        val innerH = cardHeightDp - 36
        val play = if (compact) 54 else 60
        val side = if (compact) 42 else 48
        // The cover as big as the card allows next to the text, above the buttons.
        val artDp = minOf((innerW * 0.44f).toInt(), innerH - play - 16).coerceIn(72, 170)

        cardBlur = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            alpha = if (CarUi.dark) 0.35f else 0.18f
        }
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(16))
        }
        val top = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }
        artImage = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            background = CarUi.rounded(Color.TRANSPARENT, dp(20))
        }
        artInitials = CarUi.text(context, "FM", artDp / 3.4f, Color.WHITE, bold = true).apply { gravity = Gravity.CENTER }
        artIcon = ImageView(context).apply { visibility = View.GONE }
        art = FrameLayout(context).apply {
            addView(artInitials, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(artIcon, FrameLayout.LayoutParams(dp(artDp / 2), dp(artDp / 2), Gravity.CENTER))
            addView(artImage, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            elevation = dp(8).toFloat()
        }
        top.addView(art, LinearLayout.LayoutParams(dp(artDp), dp(artDp)))
        val words = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val source = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                sourceIcon = ImageView(context)
                addView(sourceIcon, LinearLayout.LayoutParams(dp(20), dp(20)))
                sourceLabel = CarUi.text(context, "", 11f, CarUi.MUTED, bold = true).apply {
                    letterSpacing = 0.1f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                addView(sourceLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(6) })
                equalizer = CarEqualizer(context, CarUi.ACCENT)
                addView(equalizer, LinearLayout.LayoutParams(dp(18), dp(16)))
            }
            addView(source, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            title = CarUi.text(context, "", if (compact) 17f else 20f, CarUi.TEXT, bold = true).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            addView(title, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
            subtitle = CarUi.text(context, "", if (compact) 13f else 15f, CarUi.MUTED).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            addView(subtitle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
            state = CarUi.text(context, "", 11f, CarUi.ACCENT, bold = true).apply {
                setPadding(dp(10), dp(4), dp(10), dp(4))
                background = CarUi.rounded(CarUi.ACCENT_SOFT, dp(14))
                maxLines = 1
            }
            addView(state, wrap().apply { topMargin = dp(8) })
        }
        top.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(14) })
        column.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        column.addView(View(context), LinearLayout.LayoutParams(1, 0, 1f))
        val controls = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(CarUi.iconButton(context, R.drawable.car_ic_prev, side, CarUi.circle(CarUi.GLASS_STRONG), CarUi.TEXT, side * 56 / 100) { act(MediaAction.PREVIOUS) })
            playButton = CarUi.iconButton(context, R.drawable.car_ic_play, play, CarUi.circle(CarUi.ACCENT), CarUi.ON_ACCENT, play * 54 / 100) { act(MediaAction.PLAY_PAUSE) }
            addView(playButton, LinearLayout.LayoutParams(dp(play), dp(play)).apply { leftMargin = dp(22); rightMargin = dp(22) })
            addView(CarUi.iconButton(context, R.drawable.car_ic_next, side, CarUi.circle(CarUi.GLASS_STRONG), CarUi.TEXT, side * 56 / 100) { act(MediaAction.NEXT) })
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
        sourceLabel.text = Lang.str(context, R.string.car_tile_radio).uppercase()
        title.text = s?.name ?: Lang.str(context, R.string.car_tile_radio)
        subtitle.text = s?.let { detail(it) }?.ifBlank { null } ?: Lang.str(context, R.string.car_radio_live)
        state.text = when {
            s == null -> Lang.str(context, R.string.car_radio_pick)
            radioState == RadioPlayer.State.PLAYING -> "●  " + Lang.str(context, R.string.car_radio_live_badge)
            radioState == RadioPlayer.State.BUFFERING -> Lang.str(context, R.string.car_radio_state_buffering)
            radioState == RadioPlayer.State.ERROR -> Lang.str(context, R.string.car_radio_state_error)
            else -> Lang.str(context, R.string.car_radio_tap_play)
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
        val appName = PhoneMedia.appName(context, now.packageName) ?: Lang.str(context, R.string.car_phone_music)
        val icon = PhoneMedia.appIcon(context, now.packageName)
        if (icon != null) {
            sourceIcon.imageTintList = null
            sourceIcon.setImageDrawable(icon)
        } else {
            sourceIcon.setImageResource(R.drawable.car_ic_music)
            sourceIcon.imageTintList = ColorStateList.valueOf(CarUi.ACCENT)
        }
        sourceLabel.text = appName.uppercase()
        title.text = now.title.ifBlank { Lang.str(context, R.string.car_phone_music_title) }
        subtitle.text = now.artist.ifBlank { appName }
        state.text = Lang.str(context, if (now.playing) R.string.car_phone_playing else R.string.car_phone_paused)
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
        CarUi.setIcon(playButton, res)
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
        val top = Color.argb(CarUi.TINT_ALPHA, Color.red(color), Color.green(color), Color.blue(color))
        // Dynamic colour, as Android Auto's media card: the artwork's colour fading into the card.
        card.background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(top, CarUi.CARD, CarUi.CARD)).apply {
            cornerRadius = dp(26).toFloat()
            if (!CarUi.dark) setStroke(dp(1), CarUi.GLASS_EDGE)
        }
    }

    private fun detail(s: Station) = listOf(s.tags, if (s.bitrate > 0) "${s.bitrate} kbps" else "").filter { it.isNotBlank() }.joinToString("  ·  ")

    private fun wrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    companion object {
        private const val GAP = 14
        private const val HEADER_DP = 86

        /** "Selamat pagi, Fahrizal", or just "Selamat pagi" without a name. */
        fun greetingText(greeting: String, name: String) = if (name.isBlank()) greeting else "$greeting, ${name.trim()}"

        fun initials(name: String): String =
            name.split(' ', '-', '.').filter { it.isNotBlank() && it.first().isLetterOrDigit() }.take(2)
                .joinToString("") { it.first().uppercase() }.ifEmpty { "FM" }
    }
}
