package dev.caraalink.settings

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import androidx.preference.PreferenceManager
import java.util.Locale

/**
 * The app's language, chosen in Settings: the phone's own ("system"), English ("en") or Indonesian ("in").
 * Activities and the service wrap their context with [wrap]; the car screens (drawn on a display of their
 * own, whose context does not carry the choice) read their words through [str] instead.
 */
object Lang {
    const val SYSTEM = "system"
    const val ENGLISH = "en"
    const val INDONESIAN = "in"
    const val PREF = "app_language"

    fun choice(context: Context): String =
        runCatching { PreferenceManager.getDefaultSharedPreferences(context).getString(PREF, SYSTEM) }.getOrNull() ?: SYSTEM

    /** The locale to use, or null to follow the phone. */
    fun locale(context: Context): Locale? = localeFor(choice(context))

    internal fun localeFor(choice: String): Locale? = when (choice) {
        ENGLISH -> Locale.forLanguageTag("en-US")
        INDONESIAN -> Locale.forLanguageTag("id-ID")
        else -> null
    }

    /** The locale in effect: the chosen one, or the phone's. */
    fun effective(context: Context): Locale = locale(context) ?: Locale.getDefault()

    /** For speech recognition ("en-US" / "id-ID"). */
    fun speechTag(context: Context): String = effective(context).toLanguageTag()

    fun wrap(base: Context): Context {
        val locale = locale(base) ?: return base
        val config = Configuration(base.resources.configuration)
        config.setLocales(LocaleList(locale))
        return base.createConfigurationContext(config)
    }

    /** Puts the chosen language into a configuration an activity is about to apply. */
    fun applyTo(context: Context, config: Configuration?) {
        val locale = locale(context) ?: return
        config?.setLocales(LocaleList(locale))
    }

    @Volatile private var cached: Pair<String, Resources>? = null

    /** Resources in the chosen language, for any context. */
    fun res(context: Context): Resources {
        val choice = choice(context)
        if (choice == SYSTEM) return context.resources
        cached?.let { (c, r) -> if (c == choice) return r }
        val r = wrap(context.applicationContext ?: context).resources
        cached = choice to r
        return r
    }

    fun str(context: Context, id: Int): String = res(context).getString(id)

    fun str(context: Context, id: Int, vararg args: Any?): String = res(context).getString(id, *args)
}
