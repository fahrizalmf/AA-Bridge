package dev.caraalink.video

/**
 * Where the phone's screen lands on the car when mirrored, and the way back for touches.
 *
 * Android mirrors the default display into a virtual display scaled to fit and centred, keeping the aspect
 * ratio. A portrait phone on a 1920x720 panel is a narrow column in the middle; a phone turned to landscape
 * (YouTube full screen) fills most of it.
 */
object MirrorGeometry {
    data class Fit(val left: Float, val top: Float, val scale: Float)

    fun fit(phoneW: Int, phoneH: Int, carW: Int, carH: Int): Fit {
        val scale = minOf(carW.toFloat() / phoneW, carH.toFloat() / phoneH)
        return Fit((carW - phoneW * scale) / 2f, (carH - phoneH * scale) / 2f, scale)
    }

    /** A car-display point to phone-screen pixels, or null in the black bars around the picture. */
    fun toPhone(x: Float, y: Float, phoneW: Int, phoneH: Int, carW: Int, carH: Int): Pair<Float, Float>? {
        val f = fit(phoneW, phoneH, carW, carH)
        val px = (x - f.left) / f.scale
        val py = (y - f.top) / f.scale
        if (px < 0 || py < 0 || px >= phoneW || py >= phoneH) return null
        return px to py
    }

    /** Like [toPhone] but held to the screen's edge: a swipe that runs into the bars keeps going. */
    fun toPhoneClamped(x: Float, y: Float, phoneW: Int, phoneH: Int, carW: Int, carH: Int): Pair<Float, Float> {
        val f = fit(phoneW, phoneH, carW, carH)
        val px = ((x - f.left) / f.scale).coerceIn(0f, phoneW - 1f)
        val py = ((y - f.top) / f.scale).coerceIn(0f, phoneH - 1f)
        return px to py
    }
}

/**
 * Collects one finger's DOWN..UP from the car, then hands back the whole stroke so it can be replayed on
 * the phone as a single accessibility gesture (a tap, a swipe, or a long press when held).
 * Replaying after UP adds the gesture's own length as delay, but works on every Android version without
 * the continued-stroke API, whose behaviour differs between phones.
 */
class GestureRecorder(private val minStepPx: Float = 6f) {
    data class Stroke(val points: List<Pair<Float, Float>>, val durationMs: Long)

    private val points = ArrayList<Pair<Float, Float>>()
    private var downAt = -1L

    fun down(x: Float, y: Float, nowMs: Long) {
        points.clear()
        points += x to y
        downAt = nowMs
    }

    fun move(x: Float, y: Float) {
        if (downAt < 0) return
        val (lx, ly) = points.last()
        if (kotlin.math.abs(x - lx) >= minStepPx || kotlin.math.abs(y - ly) >= minStepPx) points += x to y
    }

    /** @return the finished stroke, or null when no DOWN came before. */
    fun up(x: Float, y: Float, nowMs: Long): Stroke? {
        if (downAt < 0) return null
        move(x, y)
        val duration = (nowMs - downAt).coerceIn(MIN_DURATION_MS, MAX_DURATION_MS)
        downAt = -1
        return Stroke(points.toList(), duration)
    }

    companion object {
        /** A tap shorter than this is dropped by some launchers. */
        const val MIN_DURATION_MS = 40L
        /** GestureDescription.getMaxGestureDuration() is 60 s. */
        const val MAX_DURATION_MS = 59_000L
    }
}
