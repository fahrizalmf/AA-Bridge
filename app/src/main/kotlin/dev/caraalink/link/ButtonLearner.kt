package dev.caraalink.link

/**
 * Steering-wheel buttons, whatever way the head unit sends them. Each thing the car can send is an id:
 *
 * - `key:<code>`   CarbitLink screen event type 4 (HOME 1042 and BACK 1044 come this way)
 * - `ev<t>:<code>` any other screen event type
 * - `ctrl:<type>:<hex>` a mirror control message we don't otherwise know
 * - `pxc:<cmd>:<body>`  a PXC control message (EasyConnection's own channel)
 * - `bt:<keycode>` a Bluetooth (AVRCP) media button that reached the phone
 *
 * Which of these a Suzuki head unit uses for next/previous is unknown, so the owner records them: press
 * the button twice and the id that arrived both times is bound. No Android here, so it is unit-tested.
 */
object ButtonIds {
    fun key(code: Int) = "key:$code"
    fun bt(keycode: Int) = "bt:$keycode"
    fun event(type: Int, code: Int) = "ev$type:$code"
    fun ctrl(type: Int, body: ByteArray) = "ctrl:%04X:%s".format(type, hex(body, 16))
    fun pxc(cmd: Int, body: ByteArray) = "pxc:%08X:%s".format(cmd, pxcBody(body))

    /** Printable bodies (JSON) keep their text with long numbers (times, counters) blanked; others their first bytes. */
    internal fun pxcBody(body: ByteArray): String {
        if (body.isEmpty()) return ""
        val text = String(body, Charsets.UTF_8)
        val printable = text.all { it == '\n' || it == '\r' || it == '\t' || it.code in 32..126 }
        if (!printable) return hex(body, 16)
        return text.replace(Regex("\\s+"), "").replace(Regex("\\d{5,}"), "#").take(80)
    }

    private fun hex(body: ByteArray, max: Int) = body.take(max).joinToString("") { "%02X".format(it) }

    fun isReserved(id: String) = id == key(CarKeys.KEY_HOME) || id == key(CarKeys.KEY_BACK)

    /** Discrete presses by nature; protocol messages (pxc/ctrl/ev) may also repeat on their own. */
    fun isPress(id: String) = id.startsWith("key:") || id.startsWith("bt:")

    /** Android's own media key codes, whether they come from the car (key:) or over Bluetooth (bt:). */
    val DEFAULTS: Map<String, MediaAction> = buildMap {
        for (prefix in listOf("key:", "bt:")) {
            put(prefix + 87, MediaAction.NEXT)
            put(prefix + 88, MediaAction.PREVIOUS)
            put(prefix + 85, MediaAction.PLAY_PAUSE)
            put(prefix + 126, MediaAction.PLAY_PAUSE)
            put(prefix + 127, MediaAction.PLAY_PAUSE)
        }
        put("bt:90", MediaAction.NEXT) // fast-forward held on some cars
        put("bt:89", MediaAction.PREVIOUS) // rewind
        put("bt:79", MediaAction.PLAY_PAUSE) // headset hook
    }

    fun resolve(id: String, learned: Map<String, MediaAction>): MediaAction? =
        if (isReserved(id)) null else learned[id] ?: DEFAULTS[id]

    /** One "ACTION<TAB>id" per line; ids can hold commas and colons. */
    fun encode(map: Map<String, MediaAction>): String =
        map.entries.sortedBy { it.value.ordinal }.joinToString("\n") { "${it.value.name}\t${it.key}" }

    fun decode(stored: String?): Map<String, MediaAction> =
        stored.orEmpty().lines().mapNotNull { line ->
            val tab = line.indexOf('\t').takeIf { it > 0 } ?: return@mapNotNull null
            val action = MediaAction.values().firstOrNull { it.name == line.substring(0, tab) } ?: return@mapNotNull null
            val id = line.substring(tab + 1).takeIf { it.isNotBlank() } ?: return@mapNotNull null
            id to action
        }.toMap()

    /** Binding replaces whatever that id or that action was bound to before. */
    fun bind(map: Map<String, MediaAction>, id: String, action: MediaAction): Map<String, MediaAction> =
        map.filter { it.key != id && it.value != action } + (id to action)

    /** Short text for the phone: what kind of signal it was. */
    fun describe(id: String): String = when {
        id.startsWith("key:") -> "car key ${id.removePrefix("key:")}"
        id.startsWith("bt:") -> "Bluetooth " + when (id.removePrefix("bt:")) {
            "87" -> "next"; "88" -> "previous"; "85", "79" -> "play/pause"; "126" -> "play"; "127" -> "pause"
            "90" -> "fast-forward"; "89" -> "rewind"; else -> "key ${id.removePrefix("bt:")}"
        }
        id.startsWith("pxc:") -> "EasyConnection message " + id.split(':').getOrElse(1) { "" }
        id.startsWith("ctrl:") -> "mirror control " + id.split(':').getOrElse(1) { "" }
        id.startsWith("ev") -> "screen event " + id.substringBefore(':').removePrefix("ev") + " / " + id.substringAfter(':')
        else -> id
    }
}

/**
 * Recording a steering-wheel button: the owner presses it twice; the first id that arrives on two
 * separate presses is the button. Protocol messages already seen in the [baselineMs] before recording
 * started are background traffic and never count, and two arrivals closer than [pressGapMs] are one
 * press (some cars send down and up). Thread-safe.
 */
class ButtonLearner(private val pressGapMs: Long = 400, private val baselineMs: Long = 30_000) {
    data class Result(val learned: MediaAction? = null, val firstPress: Boolean = false)

    private val seen = HashMap<String, Long>()
    private val presses = HashMap<String, Int>()
    private val lastAt = HashMap<String, Long>()
    private var excluded: Set<String> = emptySet()
    private var action: MediaAction? = null
    private var until = 0L

    @Synchronized
    fun start(action: MediaAction, nowMs: Long, timeoutMs: Long = 30_000) {
        excluded = seen.filter { (id, at) -> nowMs - at < baselineMs && !ButtonIds.isPress(id) }.keys.toSet()
        presses.clear()
        lastAt.clear()
        this.action = action
        until = nowMs + timeoutMs
    }

    @Synchronized
    fun cancel() {
        action = null
    }

    @Synchronized
    fun isLearning(nowMs: Long) = action != null && nowMs < until

    /** When [id] arrived last, before now; for telling background traffic from a fresh signal. */
    @Synchronized
    fun lastSeen(id: String): Long? = seen[id]

    @Synchronized
    fun offer(id: String, nowMs: Long): Result {
        seen[id] = nowMs
        if (seen.size > 500) seen.entries.removeIf { nowMs - it.value > baselineMs }
        val wanted = action ?: return Result()
        if (nowMs >= until) {
            action = null
            return Result()
        }
        if (ButtonIds.isReserved(id) || id in excluded) return Result()
        val last = lastAt[id]
        lastAt[id] = nowMs
        if (last != null && nowMs - last < pressGapMs) return Result()
        val count = (presses[id] ?: 0) + 1
        presses[id] = count
        if (count >= 2) {
            action = null
            return Result(learned = wanted)
        }
        return Result(firstPress = true)
    }
}
