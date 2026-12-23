package dev.caraalink.youtube

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import dev.caraalink.R

/**
 * Sign in to YouTube on the phone (real keyboard, real screen) for the car's YouTube website: same app,
 * same WebView cookies. Google's own sign-in page; AA Bridge never sees the password.
 */
class YtSignInActivity : ComponentActivity() {
    private var web: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    // The language chosen in Settings (Lang), not only the phone's.
    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(dev.caraalink.settings.Lang.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#0F172A"))
            setPadding(dp(16), dp(10), dp(8), dp(10))
            addView(TextView(this@YtSignInActivity).apply {
                text = getString(R.string.yt_sign_in_title)
                setTextColor(Color.WHITE)
                textSize = 18f
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(Button(this@YtSignInActivity).apply {
                text = getString(R.string.yt_sign_in_close)
                setOnClickListener { finish() }
            })
        }
        val webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    CookieManager.getInstance().flush()
                    // Back on YouTube with an account cookie: done.
                    if (url.contains("youtube.com") && YtAccount.isSignedIn()) {
                        Toast.makeText(this@YtSignInActivity, R.string.yt_sign_in_done, Toast.LENGTH_LONG).show()
                        finish()
                    }
                }
            }
        }
        web = webView
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            addView(bar)
            addView(webView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        })
        webView.loadUrl(YtAccount.SIGN_IN_URL)
    }

    @Deprecated("Back steps back in the page first")
    override fun onBackPressed() {
        val w = web
        if (w != null && w.canGoBack()) w.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        CookieManager.getInstance().flush()
        web?.destroy()
        web = null
        super.onDestroy()
    }
}
