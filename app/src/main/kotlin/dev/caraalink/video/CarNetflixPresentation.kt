package dev.caraalink.video

import android.annotation.SuppressLint
import android.app.Presentation
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.caraalink.R
import dev.caraalink.diagnostics.DiagnosticLogger
import dev.caraalink.settings.Lang

/**
 * Netflix's website on the car screen, driven from the head unit's touchscreen; sound plays from the phone
 * over Bluetooth. Netflix only serves its full player to desktop browsers, so the page is asked for as one;
 * the video needs Widevine DRM, which the page asks for and is allowed here. Whether a phone's DRM lets the
 * picture reach the car screen is up to the phone: some only show protected video on their own screen
 * (then the player shows black or an error), that is not something an app can or may get around.
 * Sign in once on the car screen; the cookies keep it.
 */
class CarNetflixPresentation(
    context: Context,
    display: Display,
    onHome: () -> Unit,
) : Presentation(context, display, android.R.style.Theme_DeviceDefault_NoActionBar), CarBackHandler {

    private val logger = DiagnosticLogger(context, "netflix")
    private val goHome = onHome
    private var web: WebView? = null
    private lateinit var root: FrameLayout
    private var header: View? = null
    private var showBar: View? = null
    private var fullscreen: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null

    private fun dp(v: Int) = CarUi.dp(context, v)

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val webView = CarWebView(context).apply {
            setBackgroundColor(Color.BLACK)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.userAgentString = desktopUserAgent(settings.userAgentString)
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    // "Open in the app" links have nowhere to go on the car: stay on the web.
                    val scheme = request.url.scheme
                    return scheme != "http" && scheme != "https"
                }

                // Watch the page's fields (search, e-mail, password) for the car keyboard.
                override fun onPageFinished(view: WebView, url: String?) {
                    webKeyboard?.inject()
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest) {
                    // Netflix's player asks for protected (DRM) playback; nothing else is granted.
                    val wanted = request.resources.filter { it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID }
                    logger.log("netflix: page asked for ${request.resources.joinToString()}; allowing ${wanted.joinToString().ifEmpty { "nothing" }}")
                    if (wanted.isEmpty()) request.deny() else request.grant(wanted.toTypedArray())
                }

                override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                    exitFullscreen()
                    fullscreen = view
                    fullscreenCallback = callback
                    root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                }

                override fun onHideCustomView() = exitFullscreen()
            }
        }
        web = webView
        webKeyboard = CarWebKeyboard(context, webView) { view -> showWebKeyboard(view) }.also { it.install() }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#141414"))
            setPadding(dp(14), dp(10), dp(16), dp(8))
            addView(CarUi.iconButton(context, R.drawable.car_ic_home, 48, CarUi.circle(Color.argb(60, 229, 9, 20)), Color.WHITE, 24) { goHome() })
            addView(CarUi.iconButton(context, R.drawable.car_ic_back, 48, CarUi.circle(Color.argb(40, 255, 255, 255)), Color.WHITE, 24) { if (!back()) goHome() },
                LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(10) })
            addView(CarUi.text(context, Lang.str(context, R.string.car_tile_netflix), 20f, Color.WHITE, bold = true).apply { maxLines = 1 },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(16) })
            addView(CarUi.iconButton(context, R.drawable.car_ic_replay, 48, CarUi.circle(Color.argb(40, 255, 255, 255)), Color.WHITE, 24) { web?.reload() })
            addView(CarUi.iconButton(context, R.drawable.car_ic_arrow_up, 48, CarUi.circle(Color.argb(40, 255, 255, 255)), Color.WHITE, 28) { autoBar?.hide() },
                LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(10) })
        }
        this.header = header
        val page = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            addView(header)
            addView(webView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        this.page = page
        val showBarButton = CarUi.iconButton(context, R.drawable.car_ic_arrow_down, 44, CarUi.circle(Color.argb(150, 20, 20, 20)), Color.WHITE, 28) {
            autoBar?.show()
        }
        showBar = showBarButton
        root = FrameLayout(context).apply {
            setBackgroundColor(Color.BLACK)
            addView(page, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(showBarButton, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END).apply { topMargin = dp(8); rightMargin = dp(10) })
        }
        setContentView(root)
        autoBar = CarAutoBar(header, showBarButton).also { it.show() }
        logger.log("netflix: opening $HOME_URL")
        webView.loadUrl(HOME_URL)
    }

    /** The top bar hides itself a few seconds after the last touch. */
    private var autoBar: CarAutoBar? = null
    /** Android's keyboard layout for Netflix's own fields (search, e-mail, password). */
    private var webKeyboard: CarWebKeyboard? = null
    private var page: LinearLayout? = null

    private fun showWebKeyboard(view: View?) {
        root.findViewWithTag<View>(WEB_KEYBOARD_TAG)?.let { root.removeView(it) }
        if (view == null) {
            page?.setPadding(0, 0, 0, 0)
            return
        }
        view.tag = WEB_KEYBOARD_TAG
        root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        autoBar?.hide()
        view.post { page?.setPadding(0, 0, 0, view.height) }
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
            val bar = autoBar
            if (bar != null) {
                if (!bar.visible && ev.y < dp(28) && webKeyboard?.isShown != true && fullscreen == null) bar.show() else bar.touched()
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun back(): Boolean {
        if (webKeyboard?.isShown == true) {
            webKeyboard?.close()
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

    override fun onStop() {
        autoBar?.stop()
        webKeyboard?.close()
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
        const val HOME_URL = "https://www.netflix.com/browse"
        const val WEB_KEYBOARD_TAG = "car-web-keyboard"

        /** WebView's own Chrome version, presented as desktop Chrome on Linux (Netflix's mobile site has no player). */
        fun desktopUserAgent(webViewUa: String): String {
            val chrome = Regex("Chrome/([0-9.]+)").find(webViewUa)?.groupValues?.get(1) ?: "120.0.0.0"
            return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$chrome Safari/537.36"
        }
    }
}
