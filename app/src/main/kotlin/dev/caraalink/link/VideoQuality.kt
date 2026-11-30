package dev.caraalink.link

/** Image quality the owner picks in Settings > Video. */
enum class VideoQuality { SHARP, BALANCED, FAST }

/**
 * Bitrate for the H.264 stream we send to the car.
 *
 * The car asks for a bitrate in CONFIG_CAPTURE (CarbitLink) or VIDEO_ARGS (QDLink); captures show 4 Mbit/s
 * for a 1920x720 panel, which is low for re-encoded Android Auto (map labels and small text smear). SHARP and
 * BALANCED raise it to a floor; FAST keeps exactly what the car asked for, the behaviour before this setting.
 * [MAX_BPS] stays inside H.264 Level 4 (20 Mbit/s Baseline) with plenty of room, and well under what USB 2.0
 * or Wi-Fi Direct carry.
 */
object VideoQualityPolicy {
    const val SHARP_FLOOR_BPS = 8_000_000
    const val BALANCED_FLOOR_BPS = 6_000_000
    const val MAX_BPS = 12_000_000

    /** @param requested what the car asked for, 0 if nothing. @param fallback the Settings value for that case. */
    fun carBitRate(requested: Int, fallback: Int, quality: VideoQuality): Int {
        val asked = if (requested > 0) requested else fallback
        val floor = when (quality) {
            VideoQuality.SHARP -> SHARP_FLOOR_BPS
            VideoQuality.BALANCED -> BALANCED_FLOOR_BPS
            VideoQuality.FAST -> return asked
        }
        // Never lower what the car itself asked for; only lift a low request up to the floor.
        return if (asked >= floor) asked else minOf(floor, MAX_BPS)
    }
}
