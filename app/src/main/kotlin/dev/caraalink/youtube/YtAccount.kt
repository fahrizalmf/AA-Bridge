package dev.caraalink.youtube

import android.webkit.CookieManager

/**
 * The owner's YouTube sign-in for the car's YouTube website: it lives in the app's WebView cookies, so a
 * sign-in on the phone (YtSignInActivity) also signs the car screen in.
 */
object YtAccount {
    const val SIGN_IN_URL = "https://accounts.google.com/ServiceLogin?service=youtube&passive=true" +
        "&continue=https%3A%2F%2Fm.youtube.com%2F"

    private const val YT = "https://www.youtube.com"

    fun isSignedIn(): Boolean {
        val cookies = runCatching { CookieManager.getInstance().getCookie(YT) }.getOrNull().orEmpty()
        return cookies.contains("LOGIN_INFO=") || cookies.contains("SAPISID=")
    }

    /**
     * YouTube's theme to match the car screen: at night its dark theme preference (f6=400 in its PREF cookie,
     * unless the owner picked another theme in YouTube's own settings); by day that dark flag is taken out
     * again, so YouTube follows the light page theme. Kept with whatever else PREF holds (language, region).
     */
    fun applyTheme(dark: Boolean) {
        val cm = runCatching { CookieManager.getInstance() }.getOrNull() ?: return
        val pref = cm.getCookie(YT).orEmpty().split(';').map { it.trim() }
            .firstOrNull { it.startsWith("PREF=") }?.removePrefix("PREF=")
        val updated = (if (dark) withDarkTheme(pref) else withoutDarkTheme(pref)) ?: return
        cm.setCookie(YT, "PREF=$updated; Domain=.youtube.com; Path=/; Max-Age=31536000; Secure")
        cm.flush()
    }

    fun preferDarkTheme() = applyTheme(true)

    /** PREF without the dark flag (f6=400), or null when it has none. Empty means YouTube's defaults. */
    internal fun withoutDarkTheme(pref: String?): String? {
        if (pref.isNullOrBlank()) return null
        val parts = pref.split('&')
        if (parts.none { it == "f6=400" }) return null
        return parts.filter { it != "f6=400" }.joinToString("&")
    }

    /** PREF with f6=400 added, or null when it already says which theme. */
    internal fun withDarkTheme(pref: String?): String? {
        if (pref.isNullOrBlank()) return "f6=400"
        if (pref.split('&').any { it.startsWith("f6=") }) return null
        return "$pref&f6=400"
    }

    fun signOut() {
        val cm = CookieManager.getInstance()
        cm.removeAllCookies(null)
        cm.flush()
    }
}
