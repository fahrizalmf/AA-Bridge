package dev.caraalink.video

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.caraalink.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Look of the car screens, after today's Android Auto ("Coolwalk"): a black taskbar down the left with
 * the clock, the apps as coloured round icons (the open one marked) and the phone's battery; content in
 * solid rounded cards over the background (the owner's choice); Material 3 colours, dark at night and
 * light by day (see [dark]); medium weight type. Big targets for a touchscreen at arm's length. The phone app itself stays light.
 */
object CarUi {
    /**
     * Day or night look, chosen by [CarTheme] before each screen is built: night is the dark Android Auto
     * look; day is light, like an electric car's screen in daylight (white cards on soft grey, dark text).
     */
    @Volatile var dark = true

    private class Palette(
        val background: String, val surface: String, val card: String, val glass: String, val glassStrong: String,
        val glassEdge: String, val text: String, val muted: String, val accent: String, val onAccent: String,
        val accentSoft: String, val amber: String, val red: String, val rail: String, val railEnd: String,
        val sheet: String, val field: String, val key: String, val scrim: String, val page: String,
    )

    private val NIGHT = Palette(
        background = "#000000", surface = "#1E1F23", card = "#EB1B1C20", glass = "#F02A2C31", glassStrong = "#FF383B41",
        glassEdge = "#14FFFFFF", text = "#E8EAED", muted = "#9AA0A6", accent = "#A8C7FA", onAccent = "#062E6F",
        accentSoft = "#33A8C7FA", amber = "#FDD663", red = "#F2B8B5", rail = "#000000", railEnd = "#0C0D0F",
        sheet = "#F21A1D21", field = "#FF2B2F34", key = "#FF30353B", scrim = "#99000000", page = "#0F0F0F",
    )

    private val DAY = Palette(
        background = "#EEF0F3", surface = "#FFFFFF", card = "#F7FFFFFF", glass = "#FFF1F3F6", glassStrong = "#FFE4E8ED",
        glassEdge = "#1A1B1F24", text = "#15181C", muted = "#5F6670", accent = "#0B57D0", onAccent = "#FFFFFF",
        accentSoft = "#1F0B57D0", amber = "#9A5B00", red = "#B3261E", rail = "#FFFFFF", railEnd = "#F6F7F9",
        sheet = "#F7F4F6F9", field = "#FFFFFFFF", key = "#FFFFFFFF", scrim = "#661B1F24", page = "#FFFFFF",
    )

    private val p get() = if (dark) NIGHT else DAY
    private fun c(hex: String) = Color.parseColor(hex)

    val BACKGROUND get() = c(p.background)
    val SURFACE get() = c(p.surface)
    /** Cards: the tonal surface, a touch see-through so the background's colour shows at the edges. */
    val CARD get() = c(p.card)
    /** Controls and rows on a card, and its (very faint) edge. */
    val GLASS get() = c(p.glass)
    val GLASS_STRONG get() = c(p.glassStrong)
    val GLASS_EDGE get() = c(p.glassEdge)
    val BORDER get() = GLASS_EDGE
    val TEXT get() = c(p.text)
    val MUTED get() = c(p.muted)
    /** Material 3 primary (Android Auto's blue) and what goes on it. */
    val ACCENT get() = c(p.accent)
    val ON_ACCENT get() = c(p.onAccent)
    val ACCENT_SOFT get() = c(p.accentSoft)
    val AMBER get() = c(p.amber)
    val RED get() = c(p.red)
    /** Sheets over a screen (keyboard, voice), the text field on them, keyboard keys, and the dim behind. */
    val SHEET get() = c(p.sheet)
    val FIELD get() = c(p.field)
    val KEY get() = c(p.key)
    val SCRIM get() = c(p.scrim)
    /** Behind a web page (YouTube's own background colour). */
    val PAGE get() = c(p.page)
    /** How strongly the artwork's colour tints the media card: bold at night, a pastel wash by day. */
    val TINT_ALPHA get() = if (dark) 150 else 64

    /** Medium weight, like Android Auto's titles (Roboto Medium on phones). */
    val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    // App icon discs: two-stop gradients, top-left to bottom-right.
    val APP_AA = intArrayOf(Color.parseColor("#4F8EF7"), Color.parseColor("#1A56C8"))
    val APP_VIDEO = intArrayOf(Color.parseColor("#FF5A5F"), Color.parseColor("#C62828"))
    val APP_RADIO = intArrayOf(Color.parseColor("#FFB74D"), Color.parseColor("#EF6C00"))
    val APP_HOME = intArrayOf(Color.parseColor("#5F6368"), Color.parseColor("#3C4043"))

    fun dp(context: Context, v: Int) = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics,
    ).toInt()

    /**
     * The car screen in dp. CarDisplay picks the density from the height, so it is about 540 dp tall
     * whatever the head unit's resolution; the width depends on its shape (16:9 about 960 dp, wide ones more).
     */
    fun screenWidthDp(context: Context): Int = context.resources.displayMetrics.let { (it.widthPixels / it.density).toInt() }

    fun screenHeightDp(context: Context): Int = context.resources.displayMetrics.let { (it.heightPixels / it.density).toInt() }

    /** Width of the taskbar down the left. */
    const val RAIL_DP = 84

    fun rounded(color: Int, radiusPx: Int, stroke: Int? = null, strokePx: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radiusPx.toFloat()
        if (stroke != null) setStroke(strokePx, stroke)
    }

    /** A tonal panel or control: [GLASS] fill, the faintest edge. */
    fun glass(context: Context, radiusDp: Int = 24, fill: Int = GLASS) = rounded(fill, dp(context, radiusDp), GLASS_EDGE, dp(context, 1))

    /** A dashboard card, Android Auto style: solid dark, 28 dp corners, no visible border. */
    fun card(context: Context, radiusDp: Int = 28, fill: Int = CARD) =
        if (dark) rounded(fill, dp(context, radiusDp)) else rounded(fill, dp(context, radiusDp), GLASS_EDGE, dp(context, 1))

    fun circle(colors: IntArray) = GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply { shape = GradientDrawable.OVAL }

    fun circle(color: Int) = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }

    fun text(context: Context, value: CharSequence, sizeSp: Float, color: Int = TEXT, bold: Boolean = false) = TextView(context).apply {
        text = value
        textSize = sizeSp
        setTextColor(color)
        if (bold) typeface = MEDIUM
        includeFontPadding = false
    }

    /** A round icon button, [sizeDp] across. */
    fun iconButton(context: Context, icon: Int, sizeDp: Int, background: GradientDrawable?, tint: Int, iconDp: Int = sizeDp / 2, onClick: () -> Unit): FrameLayout =
        FrameLayout(context).apply {
            this.background = background
            isClickable = true
            setOnClickListener { onClick() }
            pressable(this)
            addView(ImageView(context).apply {
                setImageResource(icon)
                imageTintList = ColorStateList.valueOf(tint)
            }, FrameLayout.LayoutParams(dp(context, iconDp), dp(context, iconDp), Gravity.CENTER))
            layoutParams = LinearLayout.LayoutParams(dp(context, sizeDp), dp(context, sizeDp))
        }

    /** Buttons give a little under the finger: shrink a touch while pressed, spring back on release. */
    fun pressable(view: View) {
        view.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.9f).scaleY(0.9f).setDuration(90).start()
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(160).start()
            }
            false
        }
    }

    /**
     * Play / pause, as on Android's own media player and Material 3: a rounded square in the accent colour,
     * the icon large inside it.
     */
    fun playButton(context: Context, icon: Int, sizeDp: Int, onClick: () -> Unit): FrameLayout =
        iconButton(context, icon, sizeDp, rounded(ACCENT, dp(context, sizeDp * 32 / 100)), ON_ACCENT, sizeDp * 52 / 100, onClick)

    /** Previous / next (and skip 10 s): just the icon, large, with no disc behind it. */
    fun skipButton(context: Context, icon: Int, sizeDp: Int, tint: Int = TEXT, onClick: () -> Unit): FrameLayout =
        iconButton(context, icon, sizeDp, null, tint, sizeDp * 80 / 100, onClick)

    /** Swaps a button's icon (play to pause and back) with a short pop instead of a jump. */
    fun setIcon(button: FrameLayout, icon: Int) {
        val image = button.getChildAt(0) as? ImageView ?: return
        if (image.tag == icon) return
        val first = image.tag == null
        image.tag = icon
        image.setImageResource(icon)
        if (first) return
        image.scaleX = 0.55f
        image.scaleY = 0.55f
        image.alpha = 0.2f
        image.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(200).start()
    }

    /** A pill button with an optional icon: filled accent when [primary], otherwise glass. */
    fun button(context: Context, label: CharSequence, primary: Boolean = false, icon: Int? = null, onClick: () -> Unit) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(dp(context, 18), dp(context, 10), dp(context, 18), dp(context, 10))
        background = if (primary) rounded(ACCENT, dp(context, 40)) else rounded(GLASS_STRONG, dp(context, 40))
        isClickable = true
        setOnClickListener { onClick() }
        val fg = if (primary) ON_ACCENT else TEXT
        if (icon != null) addView(ImageView(context).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(fg)
        }, LinearLayout.LayoutParams(dp(context, 24), dp(context, 24)).apply { if (label.isNotEmpty()) rightMargin = dp(context, 10) })
        if (label.isNotEmpty()) addView(text(context, label, 17f, fg, bold = true))
    }

    /** An app on the home screen: a big round gradient icon with its name under it, Android Auto style. */
    fun appIcon(context: Context, icon: Int, colors: IntArray, label: CharSequence, sizeDp: Int = 88, onClick: () -> Unit): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        isClickable = true
        setOnClickListener { onClick() }
        addView(FrameLayout(context).apply {
            background = circle(colors)
            addView(ImageView(context).apply {
                setImageResource(icon)
                imageTintList = ColorStateList.valueOf(Color.WHITE)
            }, FrameLayout.LayoutParams(dp(context, sizeDp * 45 / 100), dp(context, sizeDp * 45 / 100), Gravity.CENTER))
        }, LinearLayout.LayoutParams(dp(context, sizeDp), dp(context, sizeDp)))
        addView(text(context, label, 15f, TEXT).apply { gravity = Gravity.CENTER; maxLines = 1 },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(context, 10) })
    }

    /** Launcher tile used on the waiting screens: same round icon, plus a line of detail. */
    fun tile(context: Context, icon: Int, title: CharSequence, subtitle: CharSequence, colors: IntArray, onClick: () -> Unit): View =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(context, 16), dp(context, 18), dp(context, 16), dp(context, 18))
            background = card(context)
            isClickable = true
            setOnClickListener { onClick() }
            addView(FrameLayout(context).apply {
                background = circle(colors)
                addView(ImageView(context).apply {
                    setImageResource(icon)
                    imageTintList = ColorStateList.valueOf(Color.WHITE)
                }, FrameLayout.LayoutParams(dp(context, 32), dp(context, 32), Gravity.CENTER))
            }, LinearLayout.LayoutParams(dp(context, 68), dp(context, 68)))
            addView(text(context, title, 18f, TEXT, bold = true).apply { gravity = Gravity.CENTER; maxLines = 1 },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(context, 10) })
            addView(text(context, subtitle, 13f, MUTED).apply { gravity = Gravity.CENTER; maxLines = 2 },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(context, 6) })
        }

    enum class Rail { HOME, AA, YOUTUBE, RADIO }

    /**
     * The taskbar down the left of every car screen, like Android Auto's: the time on top, Home, then the
     * apps as their own coloured round icons, the open one marked with a bar beside it, and the phone's
     * battery at the bottom. A null action hides that app.
     */
    fun rail(
        context: Context,
        current: Rail,
        onHome: (() -> Unit)?,
        onAa: (() -> Unit)?,
        onYouTube: (() -> Unit)?,
        onRadio: (() -> Unit)?,
    ): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(0, dp(context, 18), 0, dp(context, 14))
        background = if (dark) GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(c(p.rail), c(p.rail), c(p.railEnd)))
        else android.graphics.drawable.LayerDrawable(arrayOf(
            GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(c(p.rail), c(p.railEnd))),
            // By day a hairline on the right edge separates the white taskbar from the grey screen.
            GradientDrawable().apply { setColor(GLASS_EDGE) },
        )).apply { setLayerInset(1, dp(context, RAIL_DP) - dp(context, 1), 0, 0, 0) }
        addView(clock(context))
        for ((which, icon, action) in listOf(
            Triple(Rail.HOME, R.drawable.car_ic_home, onHome),
            Triple(Rail.AA, R.drawable.car_ic_car, onAa),
            Triple(Rail.YOUTUBE, R.drawable.car_ic_video, onYouTube),
            Triple(Rail.RADIO, R.drawable.car_ic_radio, onRadio),
        )) {
            if (action == null) continue
            val on = which == current
            val colors = when (which) {
                Rail.HOME -> null
                Rail.AA -> APP_AA
                Rail.YOUTUBE -> APP_VIDEO
                Rail.RADIO -> APP_RADIO
            }
            val button = if (colors == null) {
                iconButton(context, icon, 52, if (on) circle(GLASS_STRONG) else circle(GLASS), if (on) ACCENT else TEXT, 26) { action() }
            } else {
                iconButton(context, icon, 52, circle(colors), Color.WHITE, 26) { action() }.apply { alpha = if (on) 1f else 0.82f }
            }
            addView(FrameLayout(context).apply {
                addView(button, FrameLayout.LayoutParams(dp(context, 52), dp(context, 52), Gravity.CENTER))
                // The open app: a short bar on the left edge, as on Android Auto's taskbar.
                if (on) addView(View(context).apply { background = rounded(ACCENT, dp(context, 3)) },
                    FrameLayout.LayoutParams(dp(context, 4), dp(context, 26), Gravity.CENTER_VERTICAL or Gravity.START))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(context, 56)).apply { topMargin = dp(context, 14) })
        }
        addView(View(context), LinearLayout.LayoutParams(1, 0, 1f))
        addView(battery(context))
    }

    /** The phone's battery, small, at the foot of the taskbar. */
    private fun battery(context: Context): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        val icon = ImageView(context).apply {
            setImageResource(R.drawable.car_ic_battery)
            imageTintList = ColorStateList.valueOf(MUTED)
        }
        val label = text(context, "", 13f, MUTED, bold = true).apply { gravity = Gravity.CENTER }
        addView(icon, LinearLayout.LayoutParams(dp(context, 20), dp(context, 20)))
        addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(context, 2) })
        val main = Handler(Looper.getMainLooper())
        val tick = object : Runnable {
            override fun run() {
                val level = runCatching {
                    context.getSystemService(android.os.BatteryManager::class.java)
                        ?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
                }.getOrDefault(-1)
                label.text = if (level in 0..100) "$level%" else ""
                visibility = if (level in 0..100) View.VISIBLE else View.GONE
                main.postDelayed(this, 60_000)
            }
        }
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = tick.run()
            override fun onViewDetachedFromWindow(v: View) = main.removeCallbacks(tick)
        })
    }

    /** HH:mm, refreshed while on screen. */
    private fun clock(context: Context): TextView = text(context, "", 22f, TEXT, bold = true).apply {
        gravity = Gravity.CENTER
        val main = Handler(Looper.getMainLooper())
        val format = SimpleDateFormat("HH:mm", Locale.getDefault())
        val tick = object : Runnable {
            override fun run() {
                text = format.format(Date())
                main.postDelayed(this, 15_000)
            }
        }
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = tick.run()
            override fun onViewDetachedFromWindow(v: View) = main.removeCallbacks(tick)
        })
    }

    /** Rail on the left, [content] filling the rest, over a dark backdrop (or [backdrop] if given). */
    fun withRail(context: Context, rail: View, content: View, backdrop: View? = null): FrameLayout = FrameLayout(context).apply {
        setBackgroundColor(BACKGROUND)
        if (backdrop != null) addView(backdrop, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(rail, LinearLayout.LayoutParams(dp(context, RAIL_DP), ViewGroup.LayoutParams.MATCH_PARENT))
            addView(content, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }
}
