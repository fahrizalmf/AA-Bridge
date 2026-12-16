package dev.caraalink.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarNameTest {
    @Test
    fun factoryPlaceholderIsHidden() {
        assertNull(displayCarName(null, "test-car-brand"))
        assertNull(displayCarName("  ", "Test Car"))
    }

    @Test
    fun ownersNameWins() {
        assertEquals("All New Ertiga", displayCarName(" All New Ertiga ", "test-car-brand"))
    }

    @Test
    fun realHeadUnitNameIsKept() {
        assertEquals("Suzuki HU", displayCarName(null, "Suzuki HU"))
        assertNull(displayCarName(null, null))
    }
}
