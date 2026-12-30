package dev.caraalink.video

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.caraalink.R

/**
 * The key area of Android's own keyboard (Gboard's layout and look), drawn on the car screen. Android can't
 * put its real keyboard on the car display -- an app's private display gets none, it would open on the
 * phone -- so this copies its layout instead: number row, QWERTY, shift (tap = once, tap twice = caps lock),
 * ?123 with the symbols, comma, space, period, Enter, and Backspace that repeats while held.
 */
class GboardKeys(
    private val context: Context,
    private val onText: (String) -> Unit,
    private val onBackspace: () -> Unit,
    private val onEnter: () -> Unit,
    /** Gboard's "hide keyboard" key on the left of the bottom row, when set. */
    private val onHide: (() -> Unit)? = null,
) {
    private enum class Layer { LETTERS, SYMBOLS, MORE }

    private var layer = Layer.LETTERS
    private var shift = false
    private var capsLock = false
    private var lastShiftTap = 0L
    private val main = Handler(Looper.getMainLooper())
    private fun dp(v: Int) = CarUi.dp(context, v)

    // Gboard's palette, light and dark.
    private val bg get() = if (CarUi.dark) Color.parseColor("#202124") else Color.parseColor("#E8EAED")
    private val keyBg get() = if (CarUi.dark) Color.parseColor("#3C4043") else Color.WHITE
    private val specialBg get() = if (CarUi.dark) Color.parseColor("#5F6368") else Color.parseColor("#C5CAD1")
    private val keyText get() = if (CarUi.dark) Color.parseColor("#E8EAED") else Color.parseColor("#202124")
    private val enterBg get() = if (CarUi.dark) Color.parseColor("#8AB4F8") else Color.parseColor("#1A73E8")
    private val enterText get() = if (CarUi.dark) Color.parseColor("#202124") else Color.WHITE

    private val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    val view: View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(bg)
        setPadding(dp(8), dp(8), dp(8), dp(10))
        isClickable = true // taps between keys don't fall through to the page
        addView(rows)
        build()
    }

    private fun build() {
        rows.removeAllViews()
        when (layer) {
            Layer.LETTERS -> {
                charRow("1234567890")
                charRow("qwertyuiop")
                charRow("asdfghjkl", sidePad = 0.5f)
                row {
                    addView(iconKey(if (capsLock) R.drawable.car_ic_capslock else R.drawable.car_ic_shift, 1.5f, special = true,
                        active = shift || capsLock) { tapShift() })
                    for (c in "zxcvbnm") addView(charKey(c))
                    addView(backspaceKey(1.5f))
                }
                bottomRow("?123") { layer = Layer.SYMBOLS; build() }
            }
            Layer.SYMBOLS -> {
                charRow("1234567890")
                charRow("@#\$_&-+()/")
                row {
                    addView(textKey("=\\<", 1.5f, special = true) { layer = Layer.MORE; build() })
                    for (c in "*\"':;!?") addView(charKey(c))
                    addView(backspaceKey(1.5f))
                }
                bottomRow("ABC") { layer = Layer.LETTERS; build() }
            }
            Layer.MORE -> {
                charRow("~`|•√π÷×¶∆")
                charRow("£¢€¥^°={}\\")
                row {
                    addView(textKey("?123", 1.5f, special = true) { layer = Layer.SYMBOLS; build() })
                    for (c in "%©®™✓[]") addView(charKey(c))
                    addView(backspaceKey(1.5f))
                }
                bottomRow("ABC") { layer = Layer.LETTERS; build() }
            }
        }
    }

    private fun bottomRow(switchLabel: String, onSwitch: () -> Unit) = row {
        addView(textKey(switchLabel, 1.4f, special = true, onTap = onSwitch))
        onHide?.let { hide -> addView(iconKey(R.drawable.car_ic_kb_hide, 1.1f, special = true) { hide() }) }
        addView(charKey(','))
        addView(textKey(" ", if (onHide != null) 4.4f else 5.5f) { type(" ") })
        addView(charKey('.'))
        addView(iconKey(R.drawable.car_ic_kb_enter, 1.6f, enter = true) { onEnter() })
    }

    private fun tapShift() {
        val now = android.os.SystemClock.elapsedRealtime()
        when {
            capsLock -> { capsLock = false; shift = false }
            shift && now - lastShiftTap < 400 -> { capsLock = true }
            else -> shift = !shift
        }
        lastShiftTap = now
        build()
    }

    private fun type(s: String) {
        onText(s)
        // One capital after shift, like Gboard; caps lock keeps it.
        if (shift && !capsLock && layer == Layer.LETTERS && s != " ") {
            shift = false
            build()
        }
    }

    private fun row(fill: LinearLayout.() -> Unit) {
        rows.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            fill()
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply { topMargin = dp(5) })
    }

    private fun charRow(keys: String, sidePad: Float = 0f) = row {
        if (sidePad > 0f) addView(View(context), LinearLayout.LayoutParams(0, 1, sidePad))
        for (c in keys) addView(charKey(c))
        if (sidePad > 0f) addView(View(context), LinearLayout.LayoutParams(0, 1, sidePad))
    }

    private fun charKey(c: Char): View {
        val shown = if (layer == Layer.LETTERS && (shift || capsLock)) c.uppercaseChar() else c
        return textKey(shown.toString(), 1f) { type(shown.toString()) }
    }

    private fun keyParams(weight: Float) = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight).apply {
        leftMargin = dp(3); rightMargin = dp(3)
    }

    private fun background(special: Boolean, enter: Boolean, active: Boolean) = CarUi.rounded(
        when {
            enter -> enterBg
            active -> if (CarUi.dark) Color.parseColor("#8AB4F8") else Color.parseColor("#D2E3FC")
            special -> specialBg
            else -> keyBg
        },
        dp(8),
    )

    private fun textKey(label: String, weight: Float, special: Boolean = false, onTap: () -> Unit) = TextView(context).apply {
        text = label
        textSize = if (label.length > 1) 17f else 22f
        gravity = Gravity.CENTER
        setTextColor(keyText)
        background = background(special, enter = false, active = false)
        isClickable = true
        setOnClickListener { onTap() }
        layoutParams = keyParams(weight)
    }

    private fun iconKey(icon: Int, weight: Float, special: Boolean = false, enter: Boolean = false, active: Boolean = false, onTap: () -> Unit) =
        FrameLayout(context).apply {
            background = background(special, enter, active)
            isClickable = true
            setOnClickListener { onTap() }
            addView(ImageView(context).apply {
                setImageResource(icon)
                imageTintList = ColorStateList.valueOf(if (enter) enterText else keyText)
            }, FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER))
            layoutParams = keyParams(weight)
        }

    /** Backspace: once on tap, then repeating while held (as on the phone). */
    private fun backspaceKey(weight: Float): View = iconKey(R.drawable.car_ic_backspace, weight, special = true) {}.apply {
        setOnClickListener(null)
        val repeat = object : Runnable {
            override fun run() {
                onBackspace()
                main.postDelayed(this, 70)
            }
        }
        setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    onBackspace()
                    main.postDelayed(repeat, 450)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    main.removeCallbacks(repeat)
                }
            }
            true
        }
    }
}
