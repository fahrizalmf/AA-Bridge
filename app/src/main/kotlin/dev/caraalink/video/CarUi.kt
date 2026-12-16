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
 * Look of the car screens, in the spirit of Android Auto's own dark UI: near-black background, a rail on
 * the left with the clock and the apps, round app icons, and see-through "glass" panels (white at ~12%
 * with a hairline edge) over a soft coloured backdrop. Big targets for a touchscreen at arm's length.
 * The phone app itself stays light.
 */
object CarUi {
    val BACKGROUND = Color.parseColor("#0B0D10")
    val SURFACE = Color.parseColor("#1A1D21")
    /** See-through panel fill and its edge. */
    val GLASS = Color.parseColor("#1FFFFFFF")
    val GLASS_STRONG = Color.parseColor("#33FFFFFF")
    val GLASS_EDGE = Color.parseColor("#29FFFFFF")
    val BORDER = GLASS_EDGE
    val TEXT = Color.parseColor("#F1F3F4")
    val MUTED = Color.parseColor("#9AA0A6")
    val ACCENT = Color.parseColor("#8AB4F8")
    val ON_ACCENT = Color.parseColor("#0B1A33")
    val ACCENT_SOFT = Color.parseColor("#338AB4F8")
    val AMBER = Color.parseColor("#FDD663")
    val RED = Color.parseColor("#F28B82")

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

    /** Width of the rail down the left. */
    const val RAIL_DP = 88

    fun rounded(color: Int, radiusPx: Int, stroke: Int? = null, strokePx: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radiusPx.toFloat()
        if (stroke != null) setStroke(strokePx, stroke)
    }

    /** A see-through panel: [GLASS] fill, [GLASS_EDGE] hairline. */
    fun glass(context: Context, radiusDp: Int = 24, fill: Int = GLASS) = rounded(fill, dp(context, radiusDp), GLASS_EDGE, dp(context, 1))

    fun circle(colors: IntArray) = GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply { shape = GradientDrawable.OVAL }

    fun circle(color: Int) = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }

    fun text(context: Context, value: CharSequence, sizeSp: Float, color: Int = TEXT, bold: Boolean = false) = TextView(context).apply {
        text = value
        textSize = sizeSp
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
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
        background = if (primary) rounded(ACCENT, dp(context, 40)) else glass(context, 40)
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
            setPadding(dp(context, 16), dp(context, 16), dp(context, 16), dp(context, 16))
            background = glass(context, 24)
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
     * The strip down the left of every car screen, like Android Auto's: the time on top, then Home,
     * Android Auto, YouTube and Radio. The current one sits in a lighter disc. A null action hides its icon.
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
        setPadding(0, dp(context, 16), 0, dp(context, 16))
        setBackgroundColor(Color.parseColor("#59000000"))
        addView(clock(context))
        for ((which, icon, action) in listOf(
            Triple(Rail.HOME, R.drawable.car_ic_home, onHome),
            Triple(Rail.AA, R.drawable.car_ic_car, onAa),
            Triple(Rail.YOUTUBE, R.drawable.car_ic_video, onYouTube),
            Triple(Rail.RADIO, R.drawable.car_ic_radio, onRadio),
        )) {
            if (action == null) continue
            val on = which == current
            addView(
                iconButton(context, icon, 56, if (on) circle(GLASS_STRONG) else null, if (on) ACCENT else TEXT, 28) { action() },
                LinearLayout.LayoutParams(dp(context, 56), dp(context, 56)).apply { topMargin = dp(context, 14) },
            )
        }
    }

    /** HH:mm, refreshed while on screen. */
    private fun clock(context: Context): TextView = text(context, "", 20f, TEXT, bold = true).apply {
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
