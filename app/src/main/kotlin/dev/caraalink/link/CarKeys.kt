package dev.caraalink.link

/** What a steering-wheel or head-unit button can do to the phone's music. */
enum class MediaAction(val androidKeyCode: Int) {
    // android.view.KeyEvent.KEYCODE_MEDIA_* values, kept as literals so this file has no Android dependency.
    NEXT(87),
    PREVIOUS(88),
    PLAY_PAUSE(85),
}

/**
 * Maps the key codes a car sends (CarbitLink mirror SCREEN_EVENT type 4) to media actions.
 *
 * The car's own codes for next/previous are not documented anywhere we have: only HOME (1042) and BACK (1044)
 * are confirmed. So a car can be taught: [learned] holds codes the owner bound in Settings, and [DEFAULTS]
 * only covers head units that pass Android's own media key codes straight through.
 */
object CarKeys {
    const val KEY_HOME = 1042
    const val KEY_BACK = 1044

    /** Android media key codes some head units forward unchanged. */
    val DEFAULTS: Map<Int, MediaAction> = mapOf(
        87 to MediaAction.NEXT,
        88 to MediaAction.PREVIOUS,
        85 to MediaAction.PLAY_PAUSE,
        126 to MediaAction.PLAY_PAUSE, // KEYCODE_MEDIA_PLAY
        127 to MediaAction.PLAY_PAUSE, // KEYCODE_MEDIA_PAUSE
    )

    /** Codes that already mean something else and can never be bound. */
    fun isReserved(code: Int) = code == KEY_HOME || code == KEY_BACK

    fun resolve(code: Int, learned: Map<Int, MediaAction>): MediaAction? =
        if (isReserved(code)) null else learned[code] ?: DEFAULTS[code]

    /** "1047=NEXT,1048=PREVIOUS" as stored in preferences; bad entries are skipped. */
    fun decode(stored: String?): Map<Int, MediaAction> =
        stored.orEmpty().split(',').mapNotNull { entry ->
            val (code, name) = entry.split('=').takeIf { it.size == 2 } ?: return@mapNotNull null
            val c = code.trim().toIntOrNull() ?: return@mapNotNull null
            val a = MediaAction.values().firstOrNull { it.name == name.trim() } ?: return@mapNotNull null
            c to a
        }.toMap()

    fun encode(map: Map<Int, MediaAction>): String =
        map.entries.sortedBy { it.key }.joinToString(",") { "${it.key}=${it.value.name}" }

    /** Binding a code to an action replaces whatever that action or that code was bound to before. */
    fun bind(map: Map<Int, MediaAction>, code: Int, action: MediaAction): Map<Int, MediaAction> =
        map.filter { it.key != code && it.value != action } + (code to action)
}

/**
 * Some head units report one press as two events (down and up) with the same code. Without this a
 * single press would skip two tracks. A press of the same button inside [windowMs] counts once.
 */
class KeyDebouncer(private val windowMs: Long = 350) {
    private var lastCode = Int.MIN_VALUE
    private var lastAt = Long.MIN_VALUE / 2

    @Synchronized
    fun accept(code: Int, nowMs: Long): Boolean {
        val repeat = code == lastCode && nowMs - lastAt < windowMs
        lastCode = code
        lastAt = nowMs
        return !repeat
    }
}

/**
 * Settings asks for "the next button the car sends is <action>". The car session reports every key here
 * first; while a request is open, the key is bound instead of acted on.
 */
object CarKeyLearner {
    data class Learned(val code: Int, val action: MediaAction)

    @Volatile private var pending: MediaAction? = null
    @Volatile private var until = 0L
    @Volatile var onLearned: ((Learned) -> Unit)? = null

    /** Last key the car sent, for the Settings screen: code and when. */
    @Volatile var lastKey: Pair<Int, Long>? = null
        private set

    fun start(action: MediaAction, nowMs: Long, timeoutMs: Long = 20_000) {
        pending = action
        until = nowMs + timeoutMs
    }

    fun cancel() {
        pending = null
    }

    fun isLearning(nowMs: Long) = pending != null && nowMs < until

    /** @return what was learned, or null when nothing was waiting (the key should then act normally). */
    fun offer(code: Int, nowMs: Long): Learned? {
        lastKey = code to nowMs
        val action = pending ?: return null
        if (nowMs >= until) {
            pending = null
            return null
        }
        if (CarKeys.isReserved(code)) return null
        pending = null
        return Learned(code, action).also { l -> onLearned?.invoke(l) }
    }
}
