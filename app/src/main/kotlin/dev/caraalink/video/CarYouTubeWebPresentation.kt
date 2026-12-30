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
import dev.caraalink.link.BtMediaButtons
import dev.caraalink.link.CarMedia
import dev.caraalink.link.MediaAction
import dev.caraalink.youtube.YtAccount
import dev.caraalink.settings.Lang

/**
 * YouTube's own mobile website on the car screen (the default YouTube mode), dark at night and light by day, signed in to
 * the owner's account when they signed in on the phone (Settings > YouTube account: same app, same
 * cookies). Driven from the head unit's touchscreen; the phone isn't mirrored. Sound plays from the phone
 * over Bluetooth. Search uses CarKeyboard, since Android's keyboard would open on the phone.
 */
class CarYouTubeWebPresentation(
    context: Context,
    display: Display,
    onHome: () -> Unit,
    private val onOpenAa: (() -> Unit)? = null,
    private val onOpenRadio: (() -> Unit)? = null,
    /** Said to the dock's voice button on the car Home: open straight on its search results. */
    private val initialQuery: String? = null,
) : Presentation(
    context, display,
    // The page follows the window's theme (prefers-color-scheme): light by day, dark at night, as the car screens.
    if (CarUi.dark) android.R.style.Theme_DeviceDefault_NoActionBar else android.R.style.Theme_DeviceDefault_Light_NoActionBar,
), CarBackHandler {

    private val logger = DiagnosticLogger(context, "youtube")
    private var web: WebView? = null
    private lateinit var root: FrameLayout
    private var fullscreen: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private var keyboard: View? = null
    private var voice: CarVoice? = null
    private lateinit var progress: View
    private lateinit var progressTrack: FrameLayout
    private var bt: BtMediaButtons? = null
    /** Left on purpose (Home, back out): nothing to pick up again later. */
    private var leaving = false
    private val goHome: () -> Unit = {
        leaving = true
        CarYouTubeResume.clear()
        onHome()
    }
    /** The page and video second, refreshed every few seconds: what to reopen after a phone call. */
    @Volatile private var lastUrl: String? = null
    @Volatile private var lastSecond = 0
    private val positionTick = object : Runnable {
        override fun run() {
            val w = web ?: return
            w.evaluateJavascript(JS_POSITION) { raw ->
                runCatching {
                    val json = org.json.JSONObject(org.json.JSONArray("[$raw]").getString(0))
                    lastUrl = json.optString("u").takeIf { it.startsWith("http") } ?: lastUrl
                    lastSecond = json.optInt("t", 0)
                }
            }
            w.postDelayed(this, 3_000)
        }
    }
    private var header: View? = null
    private var showBar: View? = null

    /** The top bar hides itself a few seconds after the last touch. */
    private var autoBar: CarAutoBar? = null
    /** Android's keyboard layout for the page's own fields (YouTube's search box, Google sign-in). */
    private var webKeyboard: CarWebKeyboard? = null
    private var page: LinearLayout? = null

    /** Shows (or with null removes) the page keyboard at the bottom; the page shrinks so the field stays in sight. */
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
                // A tap along the top edge brings the bar back; any touch keeps a shown bar up a little longer.
                if (!bar.visible && ev.y < dp(28) && webKeyboard?.isShown != true && fullscreen == null) bar.show() else bar.touched()
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private var steeringHook: ((MediaAction) -> Boolean)? = null

    private fun dp(v: Int) = CarUi.dp(context, v)

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val webView = CarWebView(context).apply {
            setBackgroundColor(CarUi.PAGE)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            // Dark: the window's theme is dark, so pages see prefers-color-scheme: dark (YouTube follows it);
            // pages with no dark style of their own are darkened by WebView.
            if (CarUi.dark && WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, true)
            }
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val url = request.url
                    // Stay on the web: "open in app" (intent:, vnd.youtube:) links have nowhere to go on the car.
                    return url.scheme != "http" && url.scheme != "https"
                }

                // Every page (and YouTube's in-page navigation keeps it): watch its text fields for the car keyboard.
                override fun onPageFinished(view: WebView, url: String?) {
                    webKeyboard?.inject()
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

                override fun onProgressChanged(view: WebView, newProgress: Int) = showProgress(newProgress)
            }
        }
        web = webView
        webKeyboard = CarWebKeyboard(context, webView) { view -> showWebKeyboard(view) }.also { it.install() }
        YtAccount.applyTheme(CarUi.dark)
        // Steering wheel: a WebView's video has no media session of its own, so Bluetooth next/previous went
        // to whatever app played last. Claim the buttons while YouTube is on the car and act on the page.
        if (dev.caraalink.settings.AppSettings.steeringKeysEnabled(context)) bt = BtMediaButtons(context.applicationContext, logger).also { it.start() }
        val hook: (MediaAction) -> Boolean = { action -> steer(action) }
        steeringHook = hook
        CarMedia.youtube = hook

        val signedIn = YtAccount.isSignedIn()
        // Android Auto style top bar: back, a search pill with the mic, home, and the account.
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(4), dp(5), dp(4))
            background = CarUi.rounded(CarUi.GLASS, dp(26), CarUi.GLASS_EDGE, dp(1))
            isClickable = true
            setOnClickListener { openKeyboard() }
            addView(android.widget.ImageView(context).apply {
                setImageResource(R.drawable.car_ic_search)
                imageTintList = android.content.res.ColorStateList.valueOf(CarUi.MUTED)
            }, LinearLayout.LayoutParams(dp(24), dp(24)))
            addView(CarUi.text(context, Lang.str(context, R.string.car_yt_search_hint), 18f, CarUi.MUTED).apply { maxLines = 1 },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(12) })
            addView(CarUi.iconButton(context, R.drawable.car_ic_mic, 44, CarUi.circle(CarUi.ACCENT), CarUi.ON_ACCENT, 22) { startVoice() })
        }
        val account = FrameLayout(context).apply {
            addView(CarUi.iconButton(context, R.drawable.car_ic_account, 48, CarUi.circle(CarUi.GLASS), if (signedIn) CarUi.TEXT else CarUi.MUTED, 28) {
                web?.loadUrl(if (signedIn) ACCOUNT_URL else HOME_URL)
                if (!signedIn) toast(R.string.car_yt_sign_in_hint)
            })
            // Green dot: signed in.
            if (signedIn) addView(View(context).apply { background = CarUi.circle(Color.parseColor("#81C995")) },
                FrameLayout.LayoutParams(dp(12), dp(12), Gravity.TOP or Gravity.END).apply { topMargin = dp(4); rightMargin = dp(4) })
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(CarUi.PAGE)
            setPadding(dp(14), dp(10), dp(16), dp(8))
            // No dock on YouTube (full height for the video): the car Home is the first button here.
            addView(CarUi.iconButton(context, R.drawable.car_ic_home, 48, CarUi.circle(CarUi.ACCENT_SOFT), CarUi.ACCENT, 24) { goHome() })
            addView(CarUi.iconButton(context, R.drawable.car_ic_back, 48, CarUi.circle(CarUi.GLASS), CarUi.TEXT, 24) { if (!back()) goHome() },
                LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(10) })
            addView(pill, LinearLayout.LayoutParams(0, dp(54), 1f).apply { leftMargin = dp(12); rightMargin = dp(12) })
            // YouTube's own start page.
            addView(CarUi.iconButton(context, R.drawable.car_ic_video, 48, CarUi.circle(CarUi.GLASS), CarUi.TEXT, 24) { web?.loadUrl(HOME_URL) })
            addView(account, LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(10) })
            // Hide the bar (search, home, ...) for the whole screen height; the small arrow in the corner brings it back.
            addView(CarUi.iconButton(context, R.drawable.car_ic_arrow_up, 48, CarUi.circle(CarUi.GLASS), CarUi.TEXT, 28) { autoBar?.hide() },
                LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(10) })
        }
        this.header = header
        // Thin loading line under the bar, like Android Auto's.
        progress = View(context).apply { background = CarUi.rounded(CarUi.ACCENT, dp(2)) }
        progressTrack = FrameLayout(context).apply {
            setBackgroundColor(CarUi.PAGE)
            addView(progress, FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        val page = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(CarUi.PAGE)
            addView(header)
            addView(progressTrack, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)))
            addView(webView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        this.page = page
        // Shown only while the bar is hidden: a small see-through arrow in the top corner, out of the video's way.
        val showBarButton = CarUi.iconButton(context, R.drawable.car_ic_arrow_down, 44, CarUi.circle(Color.argb(150, 20, 20, 20)), Color.WHITE, 28) {
            autoBar?.show()
        }
        showBar = showBarButton
        root = FrameLayout(context).apply {
            setBackgroundColor(CarUi.PAGE)
            addView(page, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(showBarButton, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END).apply { topMargin = dp(8); rightMargin = dp(10) })
        }
        setContentView(root)
        autoBar = CarAutoBar(header, showBarButton) { shown ->
            if (::progressTrack.isInitialized) progressTrack.visibility = if (shown) View.VISIBLE else View.GONE
        }.also { it.show() }
        logger.log("youtube web: opening $HOME_URL (signed in=$signedIn)")
        // Back after a phone call: the same video, from the same second.
        val resume = if (initialQuery.isNullOrBlank()) CarYouTubeResume.take() else null
        when {
            resume != null -> {
                logger.log("youtube web: picking up where it stopped: $resume")
                webView.loadUrl(resume)
            }
            initialQuery.isNullOrBlank() -> webView.loadUrl(HOME_URL)
            else -> search(initialQuery)
        }
        webView.postDelayed(positionTick, 3_000)
    }

    /** Car Back: keyboard, full screen, then a step back in YouTube; false when there's nowhere to go. */
    override fun back(): Boolean {
        if (voice?.isOpen == true) {
            voice?.close()
            return true
        }
        if (webKeyboard?.isShown == true) {
            webKeyboard?.close()
            return true
        }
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
        // The car closes YouTube now: on purpose, nothing to reopen.
        leaving = true
        CarYouTubeResume.clear()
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
        val kb = CarKeyboard(context, onClose = { closeKeyboard() }, onVoice = { closeKeyboard(); startVoice() }) { query ->
            closeKeyboard()
            search(query)
        }
        keyboard = kb.view
        root.addView(kb.view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun search(query: String) {
        if (query.isBlank()) return
        web?.loadUrl("https://m.youtube.com/results?search_query=" + Uri.encode(query.trim()))
    }

    /** Say what to look for (the phone's microphone); the results open as with typing. */
    private fun startVoice() {
        val v = voice ?: CarVoice(context, root, logger) { said -> search(said) }.also { voice = it }
        v.start()
    }

    private fun showProgress(p: Int) {
        if (!::progress.isInitialized) return
        val w = progressTrack.width
        progress.layoutParams = FrameLayout.LayoutParams(if (p >= 100) 0 else w * p.coerceIn(5, 100) / 100, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    /** A short line over the page, gone by itself. */
    private fun toast(res: Int) {
        val t = CarUi.text(context, Lang.str(context, res), 16f, CarUi.TEXT, bold = true).apply {
            setPadding(dp(18), dp(10), dp(18), dp(10))
            background = CarUi.rounded(CarUi.SHEET, dp(22), CarUi.GLASS_EDGE, dp(1))
        }
        root.addView(t, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(28) })
        root.postDelayed({ root.removeView(t) }, 4_000)
    }

    private fun closeKeyboard() {
        keyboard?.let { root.removeView(it) }
        keyboard = null
    }

    /**
     * A steering-wheel button while a video is open (watch page or Shorts): next = the player's next button,
     * else the next suggested video, else 30 s ahead; previous = back to the start, or the video before;
     * play/pause = the video itself. Anywhere else the button falls through to the radio or the phone.
     */
    private fun steer(action: MediaAction): Boolean {
        val w = web ?: return false
        val path = runCatching { Uri.parse(w.url ?: "").path.orEmpty() }.getOrDefault("")
        if (!path.startsWith("/watch") && !path.startsWith("/shorts")) return false
        val js = when (action) {
            MediaAction.NEXT -> JS_NEXT
            MediaAction.PREVIOUS -> JS_PREVIOUS
            MediaAction.PLAY_PAUSE -> JS_PLAY_PAUSE
        }
        w.evaluateJavascript(js) { result -> logger.log("youtube web: steering $action -> $result") }
        return true
    }

    override fun onStop() {
        // Closed without the owner leaving (the head unit dropped the link for a call): remember the spot.
        if (!leaving) lastUrl?.let { CarYouTubeResume.remember(CarYouTubeResume.withTime(it, lastSecond)) }
        web?.removeCallbacks(positionTick)
        autoBar?.stop()
        webKeyboard?.close()
        if (CarMedia.youtube === steeringHook) CarMedia.youtube = null
        steeringHook = null
        bt?.stop()
        bt = null
        voice?.close()
        voice = null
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
        const val ACCOUNT_URL = "https://m.youtube.com/feed/account"
        private const val WEB_KEYBOARD_TAG = "car-web-keyboard"

        const val JS_POSITION = """(function(){
  var v=document.querySelector('video');
  return JSON.stringify({u:location.href,t:v?Math.floor(v.currentTime||0):0});
})()"""

        const val JS_NEXT = """(function(){
  var sel=['.ytp-next-button','button[aria-label*="Next"]','button[aria-label*="next"]','button[aria-label*="Berikutnya"]','button[aria-label*="berikutnya"]'];
  for(var i=0;i<sel.length;i++){var b=document.querySelector(sel[i]);if(b&&b.offsetParent!==null&&!b.disabled){b.click();return 'next button';}}
  if(location.pathname.indexOf('/shorts')===0){window.scrollBy(0,window.innerHeight);return 'next short';}
  var cur=new URLSearchParams(location.search).get('v');
  var as=document.querySelectorAll('a[href*="/watch?v="]');
  for(var j=0;j<as.length;j++){var u=new URL(as[j].href,location.href);var id=u.searchParams.get('v');if(id&&id!==cur){location.href=u.href;return 'suggested '+id;}}
  var v=document.querySelector('video');
  if(v){v.currentTime=Math.min(isFinite(v.duration)?v.duration:v.currentTime+30,v.currentTime+30);return 'skip 30s';}
  return 'nothing';
})()"""

        const val JS_PREVIOUS = """(function(){
  var v=document.querySelector('video');
  if(v&&v.currentTime>5){v.currentTime=0;return 'restart';}
  if(location.pathname.indexOf('/shorts')===0){window.scrollBy(0,-window.innerHeight);return 'previous short';}
  history.back();return 'back';
})()"""

        const val JS_PLAY_PAUSE = """(function(){
  var v=document.querySelector('video');
  if(!v)return 'no video';
  if(v.paused){v.play();return 'play';}
  v.pause();return 'pause';
})()"""
    }
}

/** A car screen that steps back itself before the car's Back goes Home. */
interface CarBackHandler {
    fun back(): Boolean
}
