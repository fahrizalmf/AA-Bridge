package dev.caraalink.video

import android.app.Presentation
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import dev.caraalink.R
import dev.caraalink.settings.Lang

enum class CarScreen { WAITING, STARTING, NOT_RESPONDING, CLOSED, SUPPORT }

/** Full-screen car message shown whenever Android Auto isn't on the car screen. */
class CarStatusPresentation(
    context: Context,
    display: Display,
    private val screen: CarScreen,
    private val onOpenAa: () -> Unit,
    /** Which payment the support page shows; Developer tools overrides it to capture both. */
    private val egypt: Boolean = dev.caraalink.support.SupportAsk.inEgypt(context),
    /** The car-screen apps that need no Android Auto; null hides their tiles (Developer tools preview). */
    private val onOpenYouTube: (() -> Unit)? = null,
    private val onOpenRadio: (() -> Unit)? = null,
) : Presentation(context, display) {

    private val radioListener = dev.caraalink.radio.RadioPlayer.Listener { _, _ -> radioSubtitle?.text = radioLine() }
    private var radioSubtitle: TextView? = null

    private fun radioLine(): String {
        val p = dev.caraalink.radio.RadioPlayer
        val playing = p.state == dev.caraalink.radio.RadioPlayer.State.PLAYING || p.state == dev.caraalink.radio.RadioPlayer.State.BUFFERING
        return if (playing && p.station != null) Lang.str(context, R.string.car_radio_playing, p.station!!.name)
        else Lang.str(context, R.string.car_tile_radio_sub)
    }

    override fun onStart() {
        super.onStart()
        dev.caraalink.radio.RadioPlayer.addListener(radioListener)
    }

    override fun onStop() {
        dev.caraalink.radio.RadioPlayer.removeListener(radioListener)
        super.onStop()
    }

    /**
     * Home on the car: Android Auto, YouTube and Radio side by side. YouTube and Radio run inside AA Bridge
     * on the phone and need no Android Auto, so they are offered on the waiting screens too.
     */
    private fun launcher(withAa: Boolean): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        val tiles = ArrayList<View>()
        if (withAa) tiles += CarUi.tile(context, R.drawable.car_ic_car, Lang.str(context, R.string.car_tile_aa), Lang.str(context, R.string.car_tile_aa_sub), CarUi.APP_AA) { onOpenAa() }
        onOpenYouTube?.let { open ->
            tiles += CarUi.tile(context, R.drawable.car_ic_video, Lang.str(context, R.string.car_tile_youtube), Lang.str(context, R.string.car_tile_youtube_sub), CarUi.APP_VIDEO) { open() }
        }
        onOpenRadio?.let { open ->
            val tile = CarUi.tile(context, R.drawable.car_ic_radio, Lang.str(context, R.string.car_tile_radio), radioLine(), CarUi.APP_RADIO) { open() }
            // The subtitle is the tile's third child: keep it in step with what the radio is playing.
            radioSubtitle = ((tile as LinearLayout).getChildAt(2) as? TextView)
            tiles += tile
        }
        for ((i, t) in tiles.withIndex()) {
            addView(t, LinearLayout.LayoutParams(0, dp(260), 1f).apply {
                if (i > 0) leftMargin = dp(20)
            })
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (screen == CarScreen.SUPPORT) {
            setContentView(supportPage())
            return
        }
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(48), dp(32), dp(48), dp(32))
        }
        val title = when (screen) {
            CarScreen.WAITING -> R.string.car_waiting_title
            CarScreen.STARTING -> R.string.car_starting
            CarScreen.NOT_RESPONDING -> R.string.car_not_responding_title
            CarScreen.CLOSED -> R.string.car_home_title
            CarScreen.SUPPORT -> R.string.support_if_helped
        }
        // Amber when the driver has to act, as on the phone.
        val needsDriver = screen == CarScreen.WAITING || screen == CarScreen.NOT_RESPONDING
        column.addView(text(title, 30f, if (needsDriver) AMBER else TEXT, bold = true))
        when (screen) {
            CarScreen.WAITING -> {
                column.addView(text(R.string.car_waiting_body, 18f, MUTED))
                column.addView(menuHint(R.string.menu_start_server))
            }
            CarScreen.NOT_RESPONDING -> {
                column.addView(text(R.string.car_not_responding_body, 18f, MUTED))
                column.addView(menuHint(R.string.menu_stop_server, R.string.menu_start_server))
            }
            CarScreen.STARTING -> column.addView(
                ProgressBar(context).apply { indeterminateTintList = ColorStateList.valueOf(ACCENT) },
                spaced(dp(48), dp(48)),
            )
            CarScreen.CLOSED -> column.addView(launcher(withAa = true), spaced(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, dp(28)))
            CarScreen.SUPPORT -> Unit
        }
        // Waiting on Android Auto: YouTube and Radio still work meanwhile.
        if ((screen == CarScreen.WAITING || screen == CarScreen.NOT_RESPONDING) && (onOpenYouTube != null || onOpenRadio != null)) {
            column.addView(launcher(withAa = false), spaced(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, dp(28)))
        }
        setContentView(FrameLayout(context).apply {
            setBackgroundColor(BACKGROUND)
            addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        })
    }

    private fun text(res: Int, size: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        setText(res)
        textSize = size
        setTextColor(color)
        gravity = Gravity.CENTER
        if (bold) typeface = Typeface.DEFAULT_BOLD
        layoutParams = spaced()
    }

    /** The ⋮ button followed by the menu item(s) to tap, highlighted. */
    private fun menuHint(vararg items: Int) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        layoutParams = spaced(top = dp(24))
        addView(chip("⋮", TEXT, SURFACE))
        for (item in items) {
            addView(arrow())
            addView(chip(Lang.str(context, item), ACCENT, HIGHLIGHT))
        }
    }

    private fun chip(label: String, fg: Int, bg: Int) = TextView(context).apply {
        text = label
        textSize = 18f
        setTextColor(fg)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(18), dp(10), dp(18), dp(10))
        background = GradientDrawable().apply { setColor(bg); cornerRadius = dp(12).toFloat() }
    }

    private fun arrow() = TextView(context).apply {
        text = if (resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL) "←" else "→"
        textSize = 20f
        setTextColor(MUTED)
        setPadding(dp(12), 0, dp(12), 0)
    }

    /** Monthly support page (off in this fork): text and the two QR codes. */
    private fun supportPage(): View {
        val words = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(text(R.string.support_if_helped, 30f, TEXT, bold = true))
            addView(text(R.string.car_support_line, 20f, MUTED))
            addView(openButton(R.string.car_support_open_aa), spaced(top = dp(28)))
        }
        val codes = if (egypt) instapayCard() else paypalCard()
        // Portrait car screens are too narrow for text beside the codes, so stack them.
        val portrait = context.resources.displayMetrics.run { heightPixels > widthPixels }
        val row = LinearLayout(context).apply {
            orientation = if (portrait) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(24), dp(32), dp(24))
            if (portrait) {
                addView(words)
                addView(codes, spaced(top = dp(40)))
            } else {
                addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(codes)
            }
        }
        return FrameLayout(context).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            setBackgroundColor(BACKGROUND)
            addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
    }

    /** InstaPay's own QR card for alimorgangranite@instapay: its logo, handle and signed link. */
    private fun instapayCard() = ImageView(context).apply {
        setImageResource(R.drawable.instapay_card)
        adjustViewBounds = true
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(CARD_DP))
        background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(14).toFloat() }
        clipToOutline = true
    }

    /** A white card in the same style: PayPal's logo, the paypal.me QR code and the link. */
    private fun paypalCard() = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(20), dp(18), dp(20), dp(16))
        background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(14).toFloat() }
        addView(ImageView(context).apply { setImageResource(R.drawable.paypal_logo); adjustViewBounds = true },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(30)))
        addView(ImageView(context).apply { setImageResource(R.drawable.qr_paypal) },
            LinearLayout.LayoutParams(dp(QR_DP), dp(QR_DP)).apply { topMargin = dp(10) })
        addView(TextView(context).apply {
            text = "paypal.me/alimorgaan"
            textSize = 15f
            setTextColor(Color.parseColor("#1E2A3A"))
            typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
    }

    private fun openButton(label: Int = R.string.car_open_aa) = TextView(context).apply {
        setText(label)
        textSize = 22f
        setTextColor(CarUi.ON_ACCENT)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(40), dp(18), dp(40), dp(18))
        background = GradientDrawable().apply { setColor(BRAND); cornerRadius = dp(40).toFloat() }
        isClickable = true
        setOnClickListener { onOpenAa() }
    }

    private fun spaced(width: Int = ViewGroup.LayoutParams.WRAP_CONTENT, height: Int = ViewGroup.LayoutParams.WRAP_CONTENT, top: Int = dp(16)) =
        LinearLayout.LayoutParams(width, height).apply { topMargin = top }

    private fun dp(v: Int) = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics,
    ).toInt()

    private companion object {
        // The car screens' palette (day or night), via CarUi; read each time so it follows the theme.
        val BACKGROUND get() = CarUi.BACKGROUND
        val SURFACE get() = CarUi.GLASS_STRONG
        val HIGHLIGHT get() = CarUi.ACCENT_SOFT
        val ACCENT get() = CarUi.ACCENT
        val BRAND get() = CarUi.ACCENT
        val MUTED get() = CarUi.MUTED
        val TEXT get() = CarUi.TEXT
        val AMBER get() = CarUi.AMBER
        // About 5 car pixels per QR module, so a phone camera picks it up from the passenger seat.
        const val QR_DP = 200
        const val CARD_DP = 360
    }
}
