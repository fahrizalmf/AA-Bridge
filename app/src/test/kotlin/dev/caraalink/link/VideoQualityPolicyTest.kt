package dev.caraalink.link

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoQualityPolicyTest {
    @Test
    fun sharpLiftsTheCarsLowRequest() {
        assertEquals(8_000_000, VideoQualityPolicy.carBitRate(4_194_304, 6_000_000, VideoQuality.SHARP))
        assertEquals(6_000_000, VideoQualityPolicy.carBitRate(4_000_000, 6_000_000, VideoQuality.BALANCED))
    }

    @Test
    fun aHigherCarRequestIsKept() {
        assertEquals(15_000_000, VideoQualityPolicy.carBitRate(15_000_000, 6_000_000, VideoQuality.SHARP))
    }

    @Test
    fun fastIsExactlyTheOldBehaviour() {
        assertEquals(4_194_304, VideoQualityPolicy.carBitRate(4_194_304, 6_000_000, VideoQuality.FAST))
        assertEquals(6_000_000, VideoQualityPolicy.carBitRate(0, 6_000_000, VideoQuality.FAST))
    }

    @Test
    fun noCarRequestFallsBackToSettingsThenTheFloor() {
        assertEquals(8_000_000, VideoQualityPolicy.carBitRate(0, 6_000_000, VideoQuality.SHARP))
        assertEquals(10_000_000, VideoQualityPolicy.carBitRate(0, 10_000_000, VideoQuality.SHARP))
    }
}
