package dev.caraalink.video

import android.annotation.SuppressLint
import android.app.Presentation
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import dev.caraalink.R
import dev.caraalink.diagnostics.DiagnosticLogger
import dev.caraalink.youtube.YtAccount

/**
 * YouTube's own mobile website on the car screen (the default YouTube mode), in dark mode, signed in to
 * the owner's account when they signed in on the phone (Settings > YouTube account: same app, same
 * cookies). Driven from the head unit's touchscreen; the phone isn't mirrored. Sound plays from the phone
 * over Bluetooth. Search uses CarKeyboard, since Android's keyboard would open on the phone.
 */
class CarYouTubeWebPresentation(
    context: Context,
    display: Display,
    private val onHome: () -> Unit,
    private val onOpenAa: (() -> Unit)? = null,
    private val onOpenRadio: (() -> Unit)? = null,
) : Presentation(context, display, android.R.style.Theme_DeviceDefault_NoActionBar), CarBackHandler {

    private val logger = DiagnosticLogger(context, "youtube")
    private var web: WebView? = null
    private lateinit var root: FrameLayout
    private var fullscreen: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private var keyboard: View? = null

    private fun dp(v: Int) = CarUi.dp(context, v)

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val webView = WebView(context).apply {
            setBackgroundColor(Color.parseColor("#0F0F0F"))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            // Dark: the window's theme is dark, so pages see prefers-color-scheme: dark (YouTube follows it);
            // pages with no dark style of their own are darkened by WebView.
            if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, true)
            }
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val url = request.url
                    // Stay on the web: "open in app" (intent:, vnd.youtube:) links have nowhere to go on the car.
                    return url.scheme != "http" && url.scheme != "https"
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                    // The player's full-screen button: cover the whole car screen with the video.
                    exitFullscreen()
                    fullscreen = view
                    fullscreenCallback = callback
                    root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                }

                override fun onHideCustomView() = exitFullscreen()
            }
        }
        web = webView
        YtAccount.preferDarkTheme()

        val signedIn = YtAccount.isSignedIn()
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#0F0F0F"))
            setPadding(dp(14), dp(8), dp(16), dp(8))
            addView(CarUi.iconButton(context, R.drawable.car_ic_back, 48, CarUi.circle(CarUi.GLASS), CarUi.TEXT, 24) { back() })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(CarUi.text(context, context.getString(R.string.car_tile_youtube), 20f, CarUi.TEXT, bold = true))
                addView(CarUi.text(
                    context,
                    context.getString(if (signedIn) R.string.car_yt_signed_in else R.string.car_yt_sign_in_hint),
                    12f, if (signedIn) CarUi.ACCENT else CarUi.MUTED,
                ).apply { maxLines = 1 })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(14) })
            addView(CarUi.iconButton(context, R.drawable.car_ic_home, 48, CarUi.circle(CarUi.GLASS), CarUi.TEXT, 24) { web?.loadUrl(HOME_URL) })
            addView(CarUi.button(context, context.getString(R.string.car_search), primary = true, icon = R.drawable.car_ic_search) { openKeyboard() },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(10) })
        }
        val page = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0F0F0F"))
            addView(header)
            addView(webView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        val rail = CarUi.rail(context, CarUi.Rail.YOUTUBE, onHome = onHome, onAa = onOpenAa, onYouTube = { web?.loadUrl(HOME_URL) }, onRadio = onOpenRadio)
        root = FrameLayout(context).apply { addView(CarUi.withRail(context, rail, page)) }
        setContentView(root)
        logger.log("youtube web: opening $HOME_URL (signed in=$signedIn)")
        webView.loadUrl(HOME_URL)
    }

    /** Car Back: keyboard, full screen, then a step back in YouTube; false when there's nowhere to go. */
    override fun back(): Boolean {
        if (keyboard != null) {
            closeKeyboard()
            return true
        }
        if (fullscreen != null) {
            exitFullscreen()
            return true
        }
        val w = web ?: return false
        if (w.canGoBack()) {
            w.goBack()
            return true
        }
        return false
    }

    private fun exitFullscreen() {
        val v = fullscreen ?: return
        fullscreen = null
        root.removeView(v)
        fullscreenCallback?.onCustomViewHidden()
        fullscreenCallback = null
    }

    private fun openKeyboard() {
        if (keyboard != null) return
        val kb = CarKeyboard(context, onClose = { closeKeyboard() }) { query ->
            closeKeyboard()
            if (query.isBlank()) return@CarKeyboard
            web?.loadUrl("https://m.youtube.com/results?search_query=" + Uri.encode(query.trim()))
        }
        keyboard = kb.view
        root.addView(kb.view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun closeKeyboard() {
        keyboard?.let { root.removeView(it) }
        keyboard = null
    }

    override fun onStop() {
        // Gone from the car: stop the video and free the renderer; the sign-in stays in the cookies.
        web?.let { w ->
            runCatching {
                w.stopLoading()
                w.loadUrl("about:blank")
                (w.parent as? ViewGroup)?.removeView(w)
                w.destroy()
            }
        }
        web = null
        CookieManager.getInstance().flush()
        super.onStop()
    }

    private companion object {
        const val HOME_URL = "https://m.youtube.com/"
    }
}

/** A car screen that steps back itself before the car's Back goes Home. */
interface CarBackHandler {
    fun back(): Boolean
}
