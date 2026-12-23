package dev.caraalink.video

import android.content.Context
import dev.caraalink.aa.NightMode
import dev.caraalink.settings.AppSettings
import java.util.Calendar

/**
 * Light car screens by day, dark ones at night. "Automatic" follows the sun at the phone's last known
 * location (the same sum Android Auto's night mode uses), or the clock when there is no location;
 * Settings can also pin it to light or dark.
 */
object CarTheme {
    const val AUTO = "auto"
    const val LIGHT = "light"
    const val DARK = "dark"

    fun isDark(context: Context): Boolean = when (AppSettings.carTheme(context)) {
        LIGHT -> false
        DARK -> true
        else -> autoDark(Calendar.getInstance().get(Calendar.HOUR_OF_DAY), runCatching { NightMode.current(context) }.getOrNull())
    }

    /** The sun when we know where the phone is; otherwise night from 18:00 to 05:59 (sunset and sunrise in Indonesia). */
    fun autoDark(hour: Int, sunDown: Boolean?): Boolean = sunDown ?: (hour >= 18 || hour < 6)

    /** Sets [CarUi.dark] for the screens built next; true when that changed it. */
    fun apply(context: Context): Boolean {
        val dark = isDark(context)
        if (dark == CarUi.dark) return false
        CarUi.dark = dark
        return true
    }
}
