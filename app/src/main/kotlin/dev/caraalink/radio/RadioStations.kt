package dev.caraalink.radio

import android.content.Context
import dev.caraalink.diagnostics.DiagnosticLogger
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** One internet radio station, as Radio Browser (radio-browser.info) lists it. */
data class Station(
    val id: String,
    val name: String,
    val url: String,
    val tags: String = "",
    val bitrate: Int = 0,
    /** The station's logo, when the directory has one. */
    val favicon: String = "",
)

/**
 * Indonesian stations from Radio Browser, a free community directory of internet radio with no API key.
 * The list is cached on the phone, so the radio still opens instantly (and offline-cached) next time, and
 * favourites are kept by station id.
 */
object RadioStations {
    /** Radio Browser's own public servers; the first that answers wins. */
    private val SERVERS = listOf(
        "https://de1.api.radio-browser.info",
        "https://de2.api.radio-browser.info",
        "https://fi1.api.radio-browser.info",
        "https://nl1.api.radio-browser.info",
    )
    private const val USER_AGENT = "AABridge/1.3 (car radio)"
    private const val LIMIT = 80

    private fun cache(context: Context) = File(context.filesDir, "radio_stations.json")

    fun cached(context: Context): List<Station> =
        runCatching { parse(cache(context).readText()) }.getOrDefault(emptyList())

    /** Most-played Indonesian stations that are currently online; blocking, call off the main thread. */
    fun fetchIndonesia(context: Context, logger: DiagnosticLogger? = null): List<Station> {
        val path = "/json/stations/bycountrycodeexact/ID?order=clickcount&reverse=true&hidebroken=true&limit=$LIMIT"
        for (server in SERVERS) {
            val body = runCatching { get(server + path) }
                .onFailure { logger?.log("radio: $server failed: $it") }
                .getOrNull() ?: continue
            val stations = runCatching { parse(body) }.getOrDefault(emptyList())
            if (stations.isNotEmpty()) {
                runCatching { cache(context).writeText(body) }
                logger?.log("radio: ${stations.size} stations from $server")
                return stations
            }
        }
        return cached(context)
    }

    /** Search all Indonesian stations by name; blocking. */
    fun search(query: String, logger: DiagnosticLogger? = null): List<Station> {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val path = "/json/stations/search?name=$q&countrycode=ID&order=clickcount&reverse=true&hidebroken=true&limit=$LIMIT"
        for (server in SERVERS) {
            val body = runCatching { get(server + path) }.onFailure { logger?.log("radio search: $server failed: $it") }.getOrNull() ?: continue
            return runCatching { parse(body) }.getOrDefault(emptyList())
        }
        return emptyList()
    }

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 6_000
        c.readTimeout = 8_000
        c.setRequestProperty("User-Agent", USER_AGENT)
        try {
            if (c.responseCode !in 200..299) error("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    private fun parse(json: String): List<Station> {
        val arr = JSONArray(json)
        val out = ArrayList<Station>(arr.length())
        val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val url = o.optString("url_resolved").ifBlank { o.optString("url") }
            val name = o.optString("name").trim()
            if (url.isBlank() || name.isBlank()) continue
            // The directory has many near-duplicates of the big stations; keep the first of each name.
            if (!seen.add(name.lowercase())) continue
            out += Station(
                id = o.optString("stationuuid").ifBlank { url },
                name = name,
                url = url,
                tags = o.optString("tags").split(',').take(3).joinToString(", ") { it.trim() },
                bitrate = o.optInt("bitrate", 0),
                favicon = o.optString("favicon"),
            )
        }
        return out
    }

    // Favourites: station ids, plus the full station so a favourite still plays when it drops out of the top list.
    private fun prefs(context: Context) = context.getSharedPreferences("radio", Context.MODE_PRIVATE)

    fun favorites(context: Context): List<Station> = prefs(context).getStringSet("favorites", emptySet()).orEmpty()
        .mapNotNull { decode(it) }.sortedBy { it.name.lowercase() }

    fun isFavorite(context: Context, station: Station) = favorites(context).any { it.id == station.id }

    fun toggleFavorite(context: Context, station: Station): Boolean {
        val current = prefs(context).getStringSet("favorites", emptySet()).orEmpty().toMutableSet()
        val existing = current.firstOrNull { decode(it)?.id == station.id }
        if (existing != null) current.remove(existing) else current.add(encode(station))
        prefs(context).edit().putStringSet("favorites", current).apply()
        return existing == null
    }

    fun lastPlayed(context: Context): Station? = decode(prefs(context).getString("last", null))

    fun setLastPlayed(context: Context, station: Station) = prefs(context).edit().putString("last", encode(station)).apply()

    private const val SEP = "\u001F"

    internal fun encode(s: Station) = listOf(s.id, s.name, s.url, s.tags, s.bitrate.toString(), s.favicon).joinToString(SEP)

    internal fun decode(raw: String?): Station? {
        val p = raw?.split(SEP) ?: return null
        if (p.size < 3) return null
        return Station(p[0], p[1], p[2], p.getOrElse(3) { "" }, p.getOrElse(4) { "0" }.toIntOrNull() ?: 0, p.getOrElse(5) { "" })
    }
}
