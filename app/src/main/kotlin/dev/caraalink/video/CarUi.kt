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
 * solid dark rounded cards over a black (or the owner's chosen) background; Material 3 dark colours; medium
 * weight type. Big targets for a touchscreen at arm's length. The phone app itself stays light.
 */
object CarUi {
    val BACKGROUND = Color.parseColor("#000000")
    val SURFACE = Color.parseColor("#1E1F23")
    /** Cards: the dark tonal surface, a touch see-through so the background's colour shows at the edges. */
    val CARD = Color.parseColor("#EB1B1C20")
    /** Controls and rows on a card, and its (very faint) edge. */
    val GLASS = Color.parseColor("#F02A2C31")
    val GLASS_STRONG = Color.parseColor("#FF383B41")
    val GLASS_EDGE = Color.parseColor("#14FFFFFF")
    val BORDER = GLASS_EDGE
    val TEXT = Color.parseColor("#E8EAED")
    val MUTED = Color.parseColor("#9AA0A6")
    /** Material 3 dark primary (Android Auto's blue) and what goes on it. */
    val ACCENT = Color.parseColor("#A8C7FA")
    val ON_ACCENT = Color.parseColor("#062E6F")
    val ACCENT_SOFT = Color.parseColor("#33A8C7FA")
    val AMBER = Color.parseColor("#FDD663")
    val RED = Color.parseColor("#F2B8B5")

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
    fun card(context: Context, radiusDp: Int = 28, fill: Int = CARD) = rounded(fill, dp(context, radiusDp))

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
            addView(ImageView(context).apply {
                setImageResource(icon)
                imageTintList = ColorStateList.valueOf(tint)
            }, FrameLayout.LayoutParams(dp(context, iconDp), dp(context, iconDp), Gravity.CENTER))
            layoutParams = LinearLayout.LayoutParams(dp(context, sizeDp), dp(context, sizeDp))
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
        background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(Color.BLACK, Color.BLACK, Color.parseColor("#FF0C0D0F")))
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
