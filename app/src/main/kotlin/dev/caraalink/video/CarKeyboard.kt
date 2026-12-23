package dev.caraalink.video

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.caraalink.R
import dev.caraalink.settings.Lang

/**
 * A small QWERTY keyboard drawn on the car screen itself. Android would open its keyboard on the phone
 * (the car display is private to AA Bridge), so searching YouTube or the radio from the head unit needs
 * its own. Fills the screen with a dimmed backdrop; tap outside or Close to dismiss.
 */
class CarKeyboard(
    private val context: Context,
    private val onClose: () -> Unit,
    /** Shows a mic key (voice search) when set. */
    private val onVoice: (() -> Unit)? = null,
    private val onSearch: (String) -> Unit,
) {
    private val typed = StringBuilder()
    private lateinit var field: TextView
    private fun dp(v: Int) = CarUi.dp(context, v)

    val view: View = FrameLayout(context).apply {
        setBackgroundColor(CarUi.SCRIM)
        isClickable = true
        setOnClickListener { onClose() }
        addView(panel(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
    }

    private fun panel(): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(14), dp(18), dp(16))
        background = CarUi.rounded(CarUi.SHEET, dp(28), CarUi.GLASS_EDGE, dp(1))
        isClickable = true // taps on the panel itself don't close it
        val top = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // A search pill like Android Auto's: icon, what's typed, and the mic.
            val pill = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(4), dp(6), dp(4))
                background = CarUi.rounded(CarUi.FIELD, dp(30), CarUi.GLASS_EDGE, dp(1))
                addView(android.widget.ImageView(context).apply {
                    setImageResource(R.drawable.car_ic_search)
                    imageTintList = android.content.res.ColorStateList.valueOf(CarUi.MUTED)
                }, LinearLayout.LayoutParams(dp(24), dp(24)))
                field = CarUi.text(context, "", 22f, CarUi.TEXT, bold = true).apply {
                    hint = Lang.str(context, R.string.car_search_hint)
                    setHintTextColor(CarUi.MUTED)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    maxLines = 1
                }
                addView(field, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                if (onVoice != null) addView(CarUi.iconButton(context, R.drawable.car_ic_mic, 48, CarUi.circle(CarUi.ACCENT), CarUi.ON_ACCENT, 24) { onVoice.invoke() })
            }
            addView(pill, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(CarUi.iconButton(context, R.drawable.car_ic_back, 52, CarUi.circle(CarUi.GLASS_STRONG), CarUi.TEXT, 26) { onClose() },
                LinearLayout.LayoutParams(dp(52), dp(52)).apply { leftMargin = dp(10) })
            addView(CarUi.button(context, Lang.str(context, R.string.car_search), primary = true, icon = R.drawable.car_ic_search) { onSearch(typed.toString()) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(10) })
        }
        addView(top)
        for (row in ROWS) addView(keyRow(row), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(58)).apply { topMargin = dp(8) })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(key("Del", 1.5f) { if (typed.isNotEmpty()) typed.setLength(typed.length - 1); refresh() })
            addView(key(Lang.str(context, R.string.car_space), 6f) { typed.append(' '); refresh() })
            addView(key(Lang.str(context, R.string.car_clear), 1.5f) { typed.setLength(0); refresh() })
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(58)).apply { topMargin = dp(8) })
    }

    private fun keyRow(keys: String) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        for (c in keys) addView(key(c.toString(), 1f) { typed.append(c); refresh() })
    }

    private fun key(label: String, weight: Float, onTap: () -> Unit) = TextView(context).apply {
        text = label
        textSize = 23f
        gravity = Gravity.CENTER
        setTextColor(CarUi.TEXT)
        // Solid dark keys with soft corners, as on Android Auto's keyboard.
        background = if (CarUi.dark) CarUi.rounded(CarUi.KEY, dp(12)) else CarUi.rounded(CarUi.KEY, dp(12), CarUi.GLASS_EDGE, dp(1))
        isClickable = true
        setOnClickListener { onTap() }
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight).apply {
            leftMargin = dp(3); rightMargin = dp(3)
        }
    }

    private fun refresh() {
        field.text = typed
    }

    private companion object {
        val ROWS = listOf("1234567890", "qwertyuiop", "asdfghjkl", "zxcvbnm")
    }
}
