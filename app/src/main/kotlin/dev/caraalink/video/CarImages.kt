package dev.caraalink.video

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Station logos for the car radio: fetched once, scaled small, kept in memory. Formats Android can't decode
 * (many favicons are .ico or .svg) simply come back null and the screen shows initials instead.
 */
object CarImages {
    private const val MAX_PX = 256
    private val cache = LruCache<String, Bitmap>(64)
    private val failed = HashSet<String>()
    private val pool = Executors.newFixedThreadPool(3) { r -> Thread(r, "car-images").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())

    /** Calls [onLoaded] on the main thread with the logo, or null when there isn't a usable one. */
    fun load(url: String?, onLoaded: (Bitmap?) -> Unit) {
        if (url.isNullOrBlank()) return onLoaded(null)
        cache.get(url)?.let { return onLoaded(it) }
        if (synchronized(failed) { url in failed }) return onLoaded(null)
        pool.execute {
            val bmp = runCatching { fetch(url) }.getOrNull()
            if (bmp != null) cache.put(url, bmp) else synchronized(failed) { failed += url }
            main.post { onLoaded(bmp) }
        }
    }

    private fun fetch(url: String): Bitmap? {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 5_000
        c.readTimeout = 6_000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "AABridge/1.3 (car radio)")
        try {
            if (c.responseCode !in 200..299) return null
            val bytes = c.inputStream.use { it.readBytes() }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= MAX_PX && bounds.outHeight / (sample * 2) >= MAX_PX) sample *= 2
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        } finally {
            c.disconnect()
        }
    }

    /**
     * The logo's average colour, lifted so it reads as a tint on the dark screen; used for the radio's
     * backdrop the way Android Auto colours its media screen from the album art.
     */
    fun tint(bitmap: Bitmap): Int {
        val one = Bitmap.createScaledBitmap(bitmap, 1, 1, true)
        val c = one.getPixel(0, 0)
        val hsv = FloatArray(3)
        Color.colorToHSV(c, hsv)
        hsv[1] = (hsv[1] * 1.2f).coerceIn(0.35f, 0.85f)
        hsv[2] = hsv[2].coerceIn(0.45f, 0.75f)
        return Color.HSVToColor(hsv)
    }

    /** A steady colour per station name for stations without a usable logo. */
    fun tintFor(name: String): Int {
        val hues = floatArrayOf(210f, 265f, 330f, 20f, 160f, 190f, 40f)
        val hue = hues[(name.hashCode() and 0x7fffffff) % hues.size]
        return Color.HSVToColor(floatArrayOf(hue, 0.55f, 0.65f))
    }
}
