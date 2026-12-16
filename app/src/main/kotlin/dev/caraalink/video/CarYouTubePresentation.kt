package dev.caraalink.video

import android.annotation.SuppressLint
import android.app.Presentation
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Display
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.caraalink.R
import dev.caraalink.diagnostics.DiagnosticLogger

/**
 * YouTube on the car screen, run by AA Bridge itself: a WebView with YouTube's mobile site on the car's
 * own display, driven from the head unit's touchscreen, so the phone stays free (it is not mirroring).
 * Sound plays from the phone over Bluetooth. Search uses CarKeyboard, since Android's keyboard would open
 * on the phone. Leaving the screen tears the WebView down, which also stops the video.
 */
class CarYouTubePresentation(
    context: Context,
    display: Display,
    private val onHome: () -> Unit,
    private val onOpenAa: (() -> Unit)? = null,
    private val onOpenRadio: (() -> Unit)? = null,
) : Presentation(context, display) {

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
            setBackgroundColor(Color.BLACK)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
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
        // A slim dark header (back, title, search) over the page, Android Auto style, with the rail on the left.
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(20), dp(10))
            addView(CarUi.iconButton(context, R.drawable.car_ic_back, 60, CarUi.circle(CarUi.GLASS), CarUi.TEXT, 28) { back() })
            addView(CarUi.text(context, context.getString(R.string.car_tile_youtube), 24f, CarUi.TEXT, bold = true),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(18) })
            addView(CarUi.button(context, context.getString(R.string.car_search), primary = true, icon = R.drawable.car_ic_search) { openKeyboard() })
        }
        val page = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(header)
            addView(webView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        val rail = CarUi.rail(context, CarUi.Rail.YOUTUBE, onHome = onHome, onAa = onOpenAa, onYouTube = {}, onRadio = onOpenRadio)
        root = FrameLayout(context).apply { addView(CarUi.withRail(context, rail, page)) }
        setContentView(root)
        logger.log("youtube: opening $HOME_URL")
        webView.loadUrl(HOME_URL)
    }

    /** Car Back / the Back button: leave full screen, then step back in YouTube; false when there's nowhere to go. */
    fun back(): Boolean {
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
        // Gone from the car: stop the video and free the renderer.
        web?.let { w ->
            runCatching {
                w.stopLoading()
                w.loadUrl("about:blank")
                (w.parent as? ViewGroup)?.removeView(w)
                w.destroy()
            }
        }
        web = null
        super.onStop()
    }

    private companion object {
        const val HOME_URL = "https://m.youtube.com/"
    }
}
