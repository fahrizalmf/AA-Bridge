package dev.caraalink.video

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarThemeTest {
    @Test
    fun theSunDecidesWhenTheLocationIsKnown() {
        assertTrue(CarTheme.autoDark(hour = 12, sunDown = true))
        assertFalse(CarTheme.autoDark(hour = 22, sunDown = false))
    }

    @Test
    fun withoutALocationTheClockDecides() {
        assertTrue(CarTheme.autoDark(18, null))
        assertTrue(CarTheme.autoDark(23, null))
        assertTrue(CarTheme.autoDark(5, null))
        assertFalse(CarTheme.autoDark(6, null))
        assertFalse(CarTheme.autoDark(17, null))
    }
}
