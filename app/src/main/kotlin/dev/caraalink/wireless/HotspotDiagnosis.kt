package dev.caraalink.wireless

/**
 * Why the hotspot connection hasn't come up yet, in plain words, and whether switching the head unit's Wi-Fi
 * off and on is what's needed -- from what the search has actually seen. Shown on the phone's Home while
 * searching and after it gives up, and written to the log as "DIAGNOSIS:" lines whenever it changes.
 */
enum class HotspotVerdict(
    /** Switching the head unit's Wi-Fi off and on is the fix (as opposed to "not needed", or "try X first"). */
    val toggleWifi: Toggle,
    val log: String,
) {
    /** Nothing seen yet; the first look is still running. */
    LOOKING(Toggle.NO, "still looking (first seconds)"),

    /** The phone's hotspot is off. */
    HOTSPOT_OFF(Toggle.NO, "phone hotspot is off -- turn it on"),

    /** Hotspot on, but no head unit anywhere on it (no device, no link port, no mDNS). */
    NOT_ON_HOTSPOT(Toggle.YES, "nothing on the hotspot answers -- the head unit hasn't joined it (check its Wi-Fi; switch it off and on)"),

    /** Something is on the hotspot but the head unit's link port (10930) is closed: its link app isn't running. */
    LINK_APP_CLOSED(Toggle.TRY_FIRST, "a device is on the hotspot but its link port 10930 is closed -- open EasyConnection on the head unit; if that doesn't help, switch its Wi-Fi off and on"),

    /**
     * The link port is open, but the head unit doesn't answer mDNS either: its EasyConnection screen isn't
     * looking for a phone (it only does while that screen is open). Opening it is the fix.
     */
    LINK_SCREEN_CLOSED(Toggle.TRY_FIRST, "head unit's link port is open but it doesn't answer mDNS -- its EasyConnection screen is closed; open EasyConnection on the head unit (MFLink connects the moment it does)"),

    /** Its own mDNS record says it is already connected to another phone or channel. */
    HEAD_UNIT_BUSY(Toggle.YES, "head unit says it is already connected by another channel -- force-stop CarbitLink-EasyConnection on phones near the car, then switch the head unit's Wi-Fi off and on"),

    /** The link port is open but the head unit ignores the hello (no reply, no connect-back). */
    HELLO_IGNORED(Toggle.TRY_FIRST, "head unit's link port is open but it ignores the hello -- its EasyConnection screen is closed or it still holds an old link; open EasyConnection on the head unit"),

    /** The same for a long time even with the hello repeated: the head unit's link app is stuck on an old link. */
    HELLO_IGNORED_LONG(Toggle.YES, "head unit has ignored every hello for a while -- its link app is stuck; switch the head unit's Wi-Fi off and on (or restart it)"),

    /** It answers the hello but never connects back to the phone. */
    NO_CONNECT_BACK(Toggle.YES, "head unit answers the hello but never connects back to the phone -- switch its Wi-Fi off and on"),

    /** It connected but dropped before showing the picture. */
    DROPPED_EARLY(Toggle.NO, "head unit connected but dropped before the picture -- tap Connect again"),
    ;

    enum class Toggle { NO, TRY_FIRST, YES }
}

/**
 * Collects what one search saw and turns it into a [HotspotVerdict]. Pure bookkeeping (no Android), so the
 * rules are tested in plain JVM tests.
 */
class HotspotDiagnosis(private val now: () -> Long) {
    var hotspotOn = true
    var ourAddress: String? = null
    var deviceSeen: String? = null
        private set
    var portOpen: String? = null
        private set
    var hellos = 0
        private set
    var replies = 0
        private set
    var connectBacks = 0
        private set
    /** null = not asked yet; false = the head unit didn't answer its mDNS; true = it did. */
    var mdnsAnswered: Boolean? = null
        private set
    var mdnsBusy = false
        private set
    var droppedEarly = 0
        private set
    private val startedAt = now()
    private var ignoredSince = UNSET

    fun device(host: String) { deviceSeen = host }

    fun port(host: String) { portOpen = host }

    /** One hello sent; [reply] = the head unit answered it; [connectBack] = it connected to the phone after it. */
    fun hello(reply: Boolean, connectBack: Boolean) {
        hellos++
        if (reply) replies++
        if (connectBack) {
            connectBacks++
            ignoredSince = UNSET
        } else if (!reply && ignoredSince == UNSET) {
            ignoredSince = now()
        }
    }

    /** The head unit connected to the phone (after a hello or by itself). */
    fun connected() {
        connectBacks++
        ignoredSince = UNSET
    }

    fun dropped() { droppedEarly++ }

    /** What the head unit's own mDNS record said (or that it said nothing). */
    fun mdns(answered: Boolean, busy: Boolean = false) {
        mdnsAnswered = answered
        mdnsBusy = busy
    }

    fun verdict(): HotspotVerdict = when {
        !hotspotOn -> HotspotVerdict.HOTSPOT_OFF
        droppedEarly > 0 && connectBacks > 0 -> HotspotVerdict.DROPPED_EARLY
        connectBacks > 0 -> HotspotVerdict.LOOKING
        replies > 0 -> HotspotVerdict.NO_CONNECT_BACK
        mdnsBusy -> HotspotVerdict.HEAD_UNIT_BUSY
        portOpen != null && hellos > 0 && mdnsAnswered == false -> HotspotVerdict.LINK_SCREEN_CLOSED
        portOpen != null && hellos > 0 ->
            if (ignoredSince != UNSET && now() - ignoredSince >= IGNORED_LONG_MS) HotspotVerdict.HELLO_IGNORED_LONG
            else HotspotVerdict.HELLO_IGNORED
        portOpen != null -> HotspotVerdict.LOOKING
        deviceSeen != null -> HotspotVerdict.LINK_APP_CLOSED
        now() - startedAt < FIRST_LOOK_MS -> HotspotVerdict.LOOKING
        else -> HotspotVerdict.NOT_ON_HOTSPOT
    }

    /** One line with every count, for the log. */
    fun summary(): String =
        "hotspot=${if (hotspotOn) "on" else "off"} phone=${ourAddress ?: "unknown"} device=${deviceSeen ?: "-"} " +
            "port10930=${portOpen ?: "closed/unknown"} mdns=${when (mdnsAnswered) { null -> "not asked"; true -> if (mdnsBusy) "answered (busy)" else "answered"; false -> "silent" }} hellos=$hellos replies=$replies connectBacks=$connectBacks dropped=$droppedEarly"

    companion object {
        /** A full subnet scan takes this long: before it, "nothing found" means nothing yet. */
        const val FIRST_LOOK_MS = 12_000L

        /** Hellos ignored this long (EasyConnection had time to be opened): the link app is stuck. */
        const val IGNORED_LONG_MS = 45_000L

        private const val UNSET = Long.MIN_VALUE
    }
}
