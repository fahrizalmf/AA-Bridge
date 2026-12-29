package dev.caraalink.settings

import dev.caraalink.link.CarKeys
import dev.caraalink.link.MediaAction
import dev.caraalink.link.VideoQuality
import dev.caraalink.wireless.RememberedCar
import android.content.Context
import androidx.preference.PreferenceManager

/**
 * Typed reads over the preferences declared in res/xml/root_preferences.xml.
 * Nothing in the capture/protocol pipeline consumes these yet — they're wired
 * up as that code lands (see claude/roadmap.md Phase 2/3). Keys here must
 * stay in sync with root_preferences.xml.
 */
object AppSettings {

    enum class ResolutionMode { AUTO, CUSTOM }
    enum class UsbRoleOverride { AUTO, FORCE_ACCESSORY, FORCE_HOST }
    enum class AaAudioRoute { BT_PREFERRED, DEVICE_ONLY, PHONE_DIRECT }
    enum class CarOrientation { AUTO, LANDSCAPE, PORTRAIT }
    enum class AaFillMode { FIT, FILL }

    private fun prefs(context: Context) =
        PreferenceManager.getDefaultSharedPreferences(context)

    // No setup wizard on first launch any more: the app opens on its Home, which asks for what's missing
    // with tiles. Help › Run setup again still shows the old guide.
    fun setupComplete(context: Context): Boolean = prefs(context).getBoolean("setup_complete", true)
    fun setSetupComplete(context: Context, value: Boolean) = prefs(context).edit().putBoolean("setup_complete", value).apply()
    fun devModeConfirmed(context: Context): Boolean = prefs(context).getBoolean("dev_mode_confirmed", false)
    fun setDevModeConfirmed(context: Context, value: Boolean) = prefs(context).edit().putBoolean("dev_mode_confirmed", value).apply()
    fun carConnectedOnce(context: Context): Boolean = prefs(context).getBoolean("car_connected_once", false)
    fun setCarConnectedOnce(context: Context) = prefs(context).edit().putBoolean("car_connected_once", true).apply()

    fun supportHelped(context: Context): Boolean = prefs(context).getBoolean("support_helped", false)
    fun setSupportHelped(context: Context) = prefs(context).edit().putBoolean("support_helped", true).apply()
    fun supported(context: Context): Boolean = prefs(context).getBoolean("support_supported", false)
    fun setSupported(context: Context) = prefs(context).edit().putBoolean("support_supported", true).apply()
    fun supportPopupShownAt(context: Context): Long = prefs(context).getLong("support_popup_shown_at", 0L)
    fun setSupportPopupShownAt(context: Context, at: Long) = prefs(context).edit().putLong("support_popup_shown_at", at).apply()
    fun supportCarPageShownAt(context: Context): Long = prefs(context).getLong("support_car_page_shown_at", 0L)
    fun setSupportCarPageShownAt(context: Context, at: Long) = prefs(context).edit().putLong("support_car_page_shown_at", at).apply()

    /** Developer tools: as if Android Auto just worked and no ask was ever shown. */
    fun resetSupportAsks(context: Context) = prefs(context).edit()
        .putBoolean("support_helped", true).putBoolean("support_supported", false)
        .putLong("support_popup_shown_at", 0L).putLong("support_car_page_shown_at", 0L).apply()

    fun wirelessCar(context: Context): RememberedCar? {
        val p = prefs(context)
        val address = p.getString("wireless_car_address", null) ?: return null
        return RememberedCar(p.getString("wireless_car_name", null) ?: address, address)
    }

    fun setWirelessCar(context: Context, car: RememberedCar?) = prefs(context).edit()
        .putString("wireless_car_name", car?.name).putString("wireless_car_address", car?.address).apply()

    fun resolutionMode(context: Context): ResolutionMode =
        when (prefs(context).getString("video_resolution_mode", "auto")) {
            "custom" -> ResolutionMode.CUSTOM
            else -> ResolutionMode.AUTO
        }

    /** Only meaningful when [resolutionMode] is CUSTOM; null falls back to AUTO behavior. */
    fun customResolution(context: Context): Pair<Int, Int>? {
        val w = prefs(context).getString("video_resolution_custom_width", null)?.toIntOrNull()
        val h = prefs(context).getString("video_resolution_custom_height", null)?.toIntOrNull()
        return if (w != null && h != null) w to h else null
    }

    /**
     * Shape of the actual head unit panel -- picks which AA resolution set
     * is valid. Defaults to AUTO, which goes by what the car itself reported
     * in its `CONFIG_CAPTURE` ([dev.caraalink.link.CarScreenInfo]); the
     * manual landscape/portrait options stay for when that hasn't happened
     * yet (e.g. the on-phone preview before ever connecting to a car) or the
     * car is wrong/unavailable.
     */
    fun carOrientation(context: Context): CarOrientation =
        when (prefs(context).getString("car_orientation", "auto")) {
            "landscape" -> CarOrientation.LANDSCAPE
            "portrait" -> CarOrientation.PORTRAIT
            else -> CarOrientation.AUTO
        }

    fun frameRate(context: Context): Int =
        prefs(context).getString("video_frame_rate", "30")?.toIntOrNull() ?: 30

    fun videoBitrateKbps(context: Context): Int =
        prefs(context).getString("video_bitrate_kbps", "6000")?.toIntOrNull() ?: 6000

    /**
     * Auto-detect replicates the exact formula CarDisplay.attach() already
     * uses for the car's own virtual display -- scaled off the video's own
     * [width]x[height], not the phone's screen density (that sized the car
     * home screen correctly; the phone's own density has nothing to do with
     * how big things render on the car's panel). Manual is a straight AA
     * `density` value.
     */
    fun videoDpi(context: Context, width: Int, height: Int): Int {
        if (videoDpiAuto(context)) {
            return (minOf(width, height) / 720f * 213).toInt().coerceIn(120, 320)
        }
        return manualVideoDpi(context)
    }

    /** True if the auto-DPI formula is in use; false means a manual value was set. */
    fun videoDpiAuto(context: Context): Boolean = prefs(context).getBoolean("video_dpi_auto", true)

    fun manualVideoDpi(context: Context): Int =
        prefs(context).getString("video_dpi_manual", "160")?.toIntOrNull() ?: 160

    fun audioSampleRateHz(context: Context): Int =
        prefs(context).getString("audio_sample_rate", "48000")?.toIntOrNull() ?: 48000

    fun audioStereo(context: Context): Boolean =
        prefs(context).getBoolean("audio_stereo", true)

    fun autoReconnectUsb(context: Context): Boolean =
        prefs(context).getBoolean("auto_reconnect_usb", true)

    /** Debug-only. USB role is CONFIRMED (phone = accessory) — see claude/roadmap.md. */
    fun usbRoleOverride(context: Context): UsbRoleOverride =
        when (prefs(context).getString("usb_role_override", "auto")) {
            "accessory" -> UsbRoleOverride.FORCE_ACCESSORY
            "host" -> UsbRoleOverride.FORCE_HOST
            else -> UsbRoleOverride.AUTO
        }

    fun verboseLogging(context: Context): Boolean =
        prefs(context).getBoolean("debug_verbose_logging", false)

    fun debugOverlay(context: Context): Boolean =
        prefs(context).getBoolean("debug_overlay", false)

    fun autoSaveCrashLog(context: Context): Boolean =
        prefs(context).getBoolean("auto_save_crash_log", true)

    /**
     * When on (default), `AaServiceDiscovery.configFromSettings()` computes
     * `width_margin`/`height_margin` automatically from the car's real
     * reported screen size (CarScreenInfo) vs. the chosen AA resolution's
     * aspect ratio, instead of leaving it at 0 (plain letterbox/pillarbox)
     * or requiring a manually-typed debug value. The per-side-vs-total
     * semantics of the wire field are still unconfirmed (claude/roadmap.md)
     * -- turn this off if a live test shows the crop going the wrong way.
     */
    fun aaAutoCrop(context: Context): Boolean =
        prefs(context).getBoolean("aa_auto_crop", true)

    /**
     * Separate from Custom resolution (which is an exact owner-typed WxH):
     * a one-tap "send AA a smaller frame" toggle. AA's own adaptive bitrate
     * is out of our control (confirmed: no bitrate field in its
     * VideoConfiguration proto at all -- see AaServiceDiscovery docs), so
     * the one lever left for blockiness is fewer pixels per frame at the
     * same bitrate. Only applies to the plain auto-resolution path --
     * Custom resolution still wins outright when it's set.
     */
    fun videoDownscale720p(context: Context): Boolean = videoQuality(context) != VideoQuality.SHARP

    /**
     * Replaces the old "Downscale resolution" switch. SHARP sends AA a 1080p frame (the car's 1920 width
     * maps 1:1) and raises the car encoder's bitrate; FAST is the previous 720p behaviour.
     */
    fun videoQuality(context: Context): VideoQuality =
        when (prefs(context).getString("video_quality", null)) {
            "fast" -> VideoQuality.FAST
            "balanced" -> VideoQuality.BALANCED
            "sharp" -> VideoQuality.SHARP
            else -> VideoQuality.SHARP // the default for new and upgraded installs
        }

    /** How a head unit on a shared network is reached: it joins the phone's hotspot, or both share one Wi-Fi. */
    enum class LanMode { HOTSPOT, SAME_WIFI }

    fun lanMode(context: Context): LanMode =
        if (prefs(context).getString("lan_mode", null) == "same_wifi") LanMode.SAME_WIFI else LanMode.HOTSPOT

    fun setLanMode(context: Context, mode: LanMode) =
        prefs(context).edit().putString("lan_mode", if (mode == LanMode.SAME_WIFI) "same_wifi" else "hotspot").apply()

    /** The head unit's address on that network last time, tried before any scan. */
    fun lastHeadUnitHost(context: Context, mode: LanMode): String? = prefs(context).getString("lan_host_${mode.name}", null)

    fun setLastHeadUnitHost(context: Context, mode: LanMode, host: String) =
        prefs(context).edit().putString("lan_host_${mode.name}", host).apply()

    /** True once a hotspot/same-Wi-Fi session streamed, so opening the app can connect the same way. */
    fun lanLastUsed(context: Context): Boolean = prefs(context).getBoolean("lan_last_used", false)

    fun setLanLastUsed(context: Context, used: Boolean) = prefs(context).edit().putBoolean("lan_last_used", used).apply()

    /** Which hello ("own" or "carbitlink") the car answered last time; sent first next time. */
    fun helloFirst(context: Context): String? = prefs(context).getString("hello_first", null)

    fun setHelloFirst(context: Context, label: String) = prefs(context).edit().putString("hello_first", label).apply()

    /** Keep trying to get the car back after a wireless drop (for up to 10 minutes). */
    @Suppress("UNUSED_PARAMETER") fun autoReconnect(context: Context): Boolean = false // fresh every time: no reconnect after a drop

    /** Opening the app starts the last hotspot/same-Wi-Fi connection on its own. */
    @Suppress("UNUSED_PARAMETER") fun autoConnectOnOpen(context: Context): Boolean = false // only the Connect button connects

    /** Car screens light by day, dark at night ("auto"), or always "light" / "dark" (CarTheme). */
    fun carTheme(context: Context): String = prefs(context).getString("car_theme", "auto") ?: "auto"

    /** Start looking for the head unit (hotspot / same Wi-Fi) as soon as the phone joins the car's Bluetooth. */
    @Suppress("UNUSED_PARAMETER") fun startWithCarBluetooth(context: Context): Boolean = false // only the Connect button connects

    /** Bluetooth addresses of the car's head unit, learned while a car session was streaming. */
    fun carBluetooth(context: Context): Set<String> = prefs(context).getStringSet("car_bt_devices", emptySet()).orEmpty()

    fun addCarBluetooth(context: Context, addresses: Collection<String>) {
        val all = (carBluetooth(context) + addresses).toList().takeLast(4).toSet()
        prefs(context).edit().putStringSet("car_bt_devices", all).apply()
    }

    fun clearCarBluetooth(context: Context) = prefs(context).edit().remove("car_bt_devices").apply()

    /**
     * The phone's hotspot follows the car (when the app may switch it): on when connecting or when the car's
     * Bluetooth connects, restarted when the head unit sits on it without answering, off when the car goes off.
     */
    fun hotspotFollowsCar(context: Context): Boolean = prefs(context).getBoolean("hotspot_follows_car", true)

    /**
     * Always ready (off unless chosen): while the phone's hotspot is on, MFLink waits in the background and
     * connects the moment the head unit joins it. Off by default -- the hotspot is often on for a laptop, and
     * searching then only costs battery. Normally MFLink searches only while the app is open.
     */
    @Suppress("UNUSED_PARAMETER") fun autoHotspotWatch(context: Context): Boolean = false // nothing waits in the background

    /** null = not tried yet; false = this phone refused to let the app switch its hotspot (error 14 and the like). */
    fun hotspotSwitchWorks(context: Context): Boolean? = when (prefs(context).getInt("hotspot_switch_works", -1)) {
        1 -> true
        0 -> false
        else -> null
    }

    fun setHotspotSwitchWorks(context: Context, works: Boolean) {
        prefs(context).edit().putInt("hotspot_switch_works", if (works) 1 else 0).apply()
    }

    /** When the head unit goes away (switched off, connection lost), stop the radio, YouTube and music too. */
    fun stopWithCar(context: Context): Boolean = prefs(context).getBoolean("stop_with_car", true)

    /** The owner's own name for the car, shown on the phone's Home instead of what the head unit reports. */
    fun carDisplayName(context: Context): String? = prefs(context).getString("car_display_name", null)?.takeIf { it.isNotBlank() }

    fun setCarDisplayName(context: Context, name: String?) =
        prefs(context).edit().putString("car_display_name", name?.trim()?.takeIf { it.isNotEmpty() }).apply()

    /** Off: a car that connects shows AA Bridge's own Home first; Android Auto opens from its icon. */
    fun openAaOnConnect(context: Context): Boolean =
        phoneMode(context) == MODE_AA || prefs(context).getBoolean("open_aa_on_connect", false)

    const val MODE_MEDIA = "media"
    const val MODE_AA = "aa"

    /**
     * What the phone's Home is set up for: "media" (default) -- radio and YouTube on the car, which need no
     * Android Auto head-unit server -- or "aa", Android Auto (server status shown, opened on connect).
     */
    fun phoneMode(context: Context): String = prefs(context).getString("phone_mode", MODE_MEDIA) ?: MODE_MEDIA

    fun setPhoneMode(context: Context, mode: String) = prefs(context).edit().putString("phone_mode", mode).apply()

    /** YouTube on the car: false (default) = YouTube's website with sign-in; true = the built-in player. */
    fun youtubeBuiltInPlayer(context: Context): Boolean = prefs(context).getString("youtube_mode", "web") == "player"

    /** The car Home's background (CarBackgrounds.Preset key). */
    fun carBackground(context: Context): String = prefs(context).getString("car_background", "aurora") ?: "aurora"

    fun setCarBackground(context: Context, key: String) = prefs(context).edit().putString("car_background", key).apply()

    /** Who the car's Home greets ("Selamat pagi, Fahrizal"); empty for no name. */
    fun greetingName(context: Context): String = prefs(context).getString("car_greeting_name", "Fahrizal").orEmpty().trim()

    /** Steering-wheel buttons the owner taught in Settings, signal id (ButtonIds) -> action. */
    fun learnedButtons(context: Context): Map<String, dev.caraalink.link.MediaAction> {
        val p = prefs(context)
        p.getString("car_buttons_learned", null)?.let { return dev.caraalink.link.ButtonIds.decode(it) }
        // Taught before signals had ids: those were all CarbitLink key codes.
        return CarKeys.decode(p.getString("car_keys_learned", null)).mapKeys { dev.caraalink.link.ButtonIds.key(it.key) }
    }

    fun setLearnedButtons(context: Context, map: Map<String, dev.caraalink.link.MediaAction>) =
        prefs(context).edit().putString("car_buttons_learned", dev.caraalink.link.ButtonIds.encode(map)).apply()

    fun steeringKeysEnabled(context: Context): Boolean =
        prefs(context).getBoolean("car_keys_media", true)

    /** Moves every install once onto 720p at 30 fps, which tested much faster than 1080p at 60. */
    fun applyFastVideoDefaults(context: Context) {
        val p = prefs(context)
        if (p.getBoolean("fast_video_defaults", false)) return
        p.edit().putBoolean("video_downscale_720p", true).putString("video_frame_rate", "30")
            .putBoolean("fast_video_defaults", true).apply()
    }

    /**
     * AA only offers 9 fixed resolutions (see AaServiceDiscovery), none of
     * which matches CarbitLink's own 2.67:1 panel (confirmed: 1920x720) --
     * so AA's video can never exactly fill that screen no matter which of
     * the 9 is picked. FIT (default) letterboxes/pillarboxes so nothing is
     * ever cropped; FILL scales up to cover the whole panel at the cost of
     * clipping some of AA's UI off the top/bottom or sides.
     */
    fun aaFillMode(context: Context): AaFillMode =
        when (prefs(context).getString("aa_fill_mode", "fit")) {
            "fill" -> AaFillMode.FILL
            else -> AaFillMode.FIT
        }

    fun aaAudioRoute(context: Context): AaAudioRoute =
        when (prefs(context).getString("aa_audio_route", "phone_direct")) {
            "device_only" -> AaAudioRoute.DEVICE_ONLY
            "bt_preferred" -> AaAudioRoute.BT_PREFERRED
            else -> AaAudioRoute.PHONE_DIRECT
        }

    fun updateAutoCheck(context: Context): Boolean =
        prefs(context).getBoolean("update_auto_check", true)
}
