package dev.caraalink.video

import android.os.SystemClock

/**
 * Where YouTube was on the car when the head unit dropped the link (an incoming call): the page and the second
 * of the video. The next car screen of the same drive opens YouTube right there instead of the car Home, so the
 * video goes on from where it stopped. Leaving YouTube on purpose (Home, back) or the drive ending forgets it.
 */
object CarYouTubeResume {
    private const val KEEP_MS = 60 * 60_000L

    @Volatile private var url: String? = null
    @Volatile private var savedAt = 0L

    fun remember(pageUrl: String) {
        url = pageUrl
        savedAt = SystemClock.elapsedRealtime()
    }

    fun clear() {
        url = null
    }

    fun pending(): Boolean = url != null && SystemClock.elapsedRealtime() - savedAt < KEEP_MS

    /** The page to reopen (once), or null. */
    fun take(): String? {
        val u = url ?: return null
        url = null
        return if (SystemClock.elapsedRealtime() - savedAt < KEEP_MS) u else null
    }

    /** A watch page with its position: `t=` set to [seconds] (YouTube starts the video there). */
    fun withTime(pageUrl: String, seconds: Int): String {
        if (seconds <= 0 || !pageUrl.contains("/watch")) return pageUrl
        val base = pageUrl.replace(Regex("([?&])t=[^&#]*&?"), "$1").trimEnd('&', '?')
        return base + (if (base.contains('?')) "&" else "?") + "t=${seconds}s"
    }
}
