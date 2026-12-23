package dev.caraalink.video

import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import dev.caraalink.R
import dev.caraalink.aa.NightMode
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.util.Locale

/**
 * The weather for the car Home's weather card: now, and the next four days. From Open-Meteo (free, no
 * account or key), for the phone's last known location; Jakarta when there is none. Kept for 30 minutes.
 */
object CarWeather {
    data class Day(val label: String, val code: Int, val max: Int)
    data class Report(val temp: Int, val code: Int, val isDay: Boolean, val city: String?, val days: List<Day>, val at: Long)

    private const val FRESH_MS = 30 * 60_000L
    private const val JAKARTA_LAT = -6.2
    private const val JAKARTA_LON = 106.85

    @Volatile var last: Report? = null
        private set
    @Volatile private var loading = false
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** The cached report at once when it is fresh; otherwise fetched in the background. [onResult] on the main thread. */
    fun get(context: Context, onResult: (Report?) -> Unit) {
        val cached = last
        if (cached != null && System.currentTimeMillis() - cached.at < FRESH_MS) {
            onResult(cached)
            return
        }
        if (cached != null) onResult(cached)
        if (loading) return
        loading = true
        val app = context.applicationContext
        Thread({
            val report = runCatching { fetch(app) }.getOrNull()
            loading = false
            if (report != null) last = report
            main.post { onResult(report ?: last) }
        }, "car-weather").apply { isDaemon = true }.start()
    }

    private fun fetch(context: Context): Report {
        val here = runCatching { NightMode.lastLocation(context) }.getOrNull()
        val lat = here?.latitude ?: JAKARTA_LAT
        val lon = here?.longitude ?: JAKARTA_LON
        val city = if (here == null) "Jakarta" else cityName(context, lat, lon)
        val url = URL(String.format(Locale.US,
            "https://api.open-meteo.com/v1/forecast?latitude=%.3f&longitude=%.3f&current=temperature_2m,weather_code,is_day" +
                "&daily=weather_code,temperature_2m_max&timezone=auto&forecast_days=5", lat, lon))
        val conn = (url.openConnection() as HttpURLConnection).apply { connectTimeout = 8000; readTimeout = 8000 }
        val body = try { conn.inputStream.bufferedReader().use { it.readText() } } finally { conn.disconnect() }
        return parse(body, city, System.currentTimeMillis())
    }

    @Suppress("DEPRECATION")
    private fun cityName(context: Context, lat: Double, lon: Double): String? = runCatching {
        val a = android.location.Geocoder(context, Locale.forLanguageTag("id-ID")).getFromLocation(lat, lon, 1)?.firstOrNull()
        a?.locality ?: a?.subAdminArea ?: a?.adminArea
    }.getOrNull()

    /** Open-Meteo's answer: now, and the days after today (up to four), labelled in Indonesian. */
    internal fun parse(json: String, city: String?, now: Long): Report {
        val o = JSONObject(json)
        val current = o.getJSONObject("current")
        val daily = o.getJSONObject("daily")
        val dates = daily.getJSONArray("time")
        val codes = daily.getJSONArray("weather_code")
        val maxes = daily.getJSONArray("temperature_2m_max")
        val days = (1 until dates.length()).take(4).map { i ->
            Day(dayLabel(LocalDate.parse(dates.getString(i))), codes.optInt(i), Math.round(maxes.optDouble(i)).toInt())
        }
        return Report(
            temp = Math.round(current.optDouble("temperature_2m")).toInt(),
            code = current.optInt("weather_code"),
            isDay = current.optInt("is_day", 1) == 1,
            city = city,
            days = days,
            at = now,
        )
    }

    internal fun dayLabel(date: LocalDate): String = when (date.dayOfWeek.value) {
        1 -> "Sen"; 2 -> "Sel"; 3 -> "Rab"; 4 -> "Kam"; 5 -> "Jum"; 6 -> "Sab"; else -> "Min"
    }

    /** WMO weather codes, as Open-Meteo gives them, to a short Indonesian word. */
    fun label(code: Int): String = when (code) {
        0 -> "Cerah"
        1, 2 -> "Cerah berawan"
        3 -> "Berawan"
        45, 48 -> "Berkabut"
        in 51..57 -> "Gerimis"
        in 61..67, in 80..82 -> "Hujan"
        in 71..77, 85, 86 -> "Salju"
        in 95..99 -> "Badai petir"
        else -> "—"
    }

    fun icon(code: Int, day: Boolean = true): Int = when (code) {
        0 -> if (day) R.drawable.car_ic_w_sunny else R.drawable.car_ic_w_night
        1, 2 -> if (day) R.drawable.car_ic_w_partly_day else R.drawable.car_ic_w_partly_night
        3 -> R.drawable.car_ic_w_cloud
        45, 48 -> R.drawable.car_ic_w_fog
        in 51..67, in 80..82 -> R.drawable.car_ic_w_rain
        in 71..77, 85, 86 -> R.drawable.car_ic_w_snow
        in 95..99 -> R.drawable.car_ic_w_storm
        else -> R.drawable.car_ic_w_cloud
    }

    /** The icon's colour: sun yellow, clouds grey, rain blue, storms violet. */
    fun color(code: Int, day: Boolean = true): Int = when (code) {
        0, 1, 2 -> if (day) Color.parseColor("#FFB300") else Color.parseColor("#B39DDB")
        in 51..67, in 80..82 -> Color.parseColor("#42A5F5")
        in 95..99 -> Color.parseColor("#7E57C2")
        else -> Color.parseColor("#90A4AE")
    }
}
