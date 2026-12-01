package dev.caraalink.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class MirrorGeometryTest {
    private fun close(expected: Float, actual: Float) = assertEquals(expected, actual, 0.5f)

    @Test
    fun landscapePhoneFillsTheCarHeight() {
        // 2400x1080 phone turned sideways on a 1920x720 panel: height-bound, bars left and right.
        val f = MirrorGeometry.fit(2400, 1080, 1920, 720)
        close(0.6667f * 100, f.scale * 100)
        close(160f, f.left)
        close(0f, f.top)
    }

    @Test
    fun carCentreIsPhoneCentre() {
        val p = MirrorGeometry.toPhone(960f, 360f, 2400, 1080, 1920, 720)!!
        close(1200f, p.first)
        close(540f, p.second)
    }

    @Test
    fun portraitPhoneIsANarrowColumn() {
        val f = MirrorGeometry.fit(1080, 2400, 1920, 720)
        close(0.3f * 100, f.scale * 100)
        close(960f - 1080 * 0.3f / 2, f.left)
        // Touching the bars beside it does nothing.
        assertNull(MirrorGeometry.toPhone(100f, 360f, 1080, 2400, 1920, 720))
        assertNotNull(MirrorGeometry.toPhone(960f, 360f, 1080, 2400, 1920, 720))
    }

    @Test
    fun clampedPointsStayOnScreen() {
        val p = MirrorGeometry.toPhoneClamped(5f, -40f, 2400, 1080, 1920, 720)
        assertEquals(0f, p.first, 0f)
        assertEquals(0f, p.second, 0f)
        val q = MirrorGeometry.toPhoneClamped(1919f, 900f, 2400, 1080, 1920, 720)
        assertEquals(2399f, q.first, 0f)
        assertEquals(1079f, q.second, 0f)
    }

    @Test
    fun aTapIsOnePointAndAMinimumDuration() {
        val g = GestureRecorder()
        g.down(100f, 200f, 1_000)
        g.move(102f, 201f) // finger jitter under the step
        val s = g.up(101f, 200f, 1_010)!!
        assertEquals(listOf(100f to 200f), s.points)
        assertEquals(GestureRecorder.MIN_DURATION_MS, s.durationMs)
    }

    @Test
    fun aSwipeKeepsItsPathAndTime() {
        val g = GestureRecorder()
        g.down(100f, 500f, 0)
        g.move(100f, 400f)
        g.move(100f, 300f)
        val s = g.up(100f, 200f, 250)!!
        assertEquals(listOf(100f to 500f, 100f to 400f, 100f to 300f, 100f to 200f), s.points)
        assertEquals(250L, s.durationMs)
    }

    @Test
    fun upWithoutDownIsIgnored() {
        val g = GestureRecorder()
        assertNull(g.up(1f, 1f, 10))
        g.down(1f, 1f, 0)
        g.up(1f, 1f, 50)
        assertNull("one DOWN gives one stroke", g.up(1f, 1f, 60))
    }
}
