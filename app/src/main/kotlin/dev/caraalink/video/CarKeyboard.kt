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

/**
 * A small QWERTY keyboard drawn on the car screen itself. Android would open its keyboard on the phone
 * (the car display is private to AA Bridge), so searching YouTube or the radio from the head unit needs
 * its own. Fills the screen with a dimmed backdrop; tap outside or Close to dismiss.
 */
class CarKeyboard(
    private val context: Context,
    private val onClose: () -> Unit,
    private val onSearch: (String) -> Unit,
) {
    private val typed = StringBuilder()
    private lateinit var field: TextView
    private fun dp(v: Int) = CarUi.dp(context, v)

    val view: View = FrameLayout(context).apply {
        setBackgroundColor(Color.parseColor("#99000000"))
        isClickable = true
        setOnClickListener { onClose() }
        addView(panel(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
    }

    private fun panel(): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(16))
        background = CarUi.glass(context, 28, Color.parseColor("#E61A1D21"))
        isClickable = true // taps on the panel itself don't close it
        val top = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            field = CarUi.text(context, "", 24f, CarUi.TEXT, bold = true).apply {
                hint = context.getString(R.string.car_search_hint)
                setHintTextColor(CarUi.MUTED)
                setPadding(dp(18), dp(12), dp(18), dp(12))
                background = CarUi.glass(context, 18)
                maxLines = 1
            }
            addView(field, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(CarUi.button(context, context.getString(R.string.car_close)) { onClose() },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(10) })
            addView(CarUi.button(context, context.getString(R.string.car_search), primary = true) { onSearch(typed.toString()) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(10) })
        }
        addView(top)
        for (row in ROWS) addView(keyRow(row), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64)).apply { topMargin = dp(8) })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(key("Del", 1.5f) { if (typed.isNotEmpty()) typed.setLength(typed.length - 1); refresh() })
            addView(key(context.getString(R.string.car_space), 6f) { typed.append(' '); refresh() })
            addView(key(context.getString(R.string.car_clear), 1.5f) { typed.setLength(0); refresh() })
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64)).apply { topMargin = dp(8) })
    }

    private fun keyRow(keys: String) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        for (c in keys) addView(key(c.toString(), 1f) { typed.append(c); refresh() })
    }

    private fun key(label: String, weight: Float, onTap: () -> Unit) = TextView(context).apply {
        text = label
        textSize = 24f
        gravity = Gravity.CENTER
        setTextColor(CarUi.TEXT)
        background = CarUi.glass(context, 14)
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
