package dev.caraalink.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FieldStateTest {
    @Test fun parsesJsResult() {
        assertEquals(FieldState("3", 5), FieldState.parse("\"3:5\""))
        assertEquals(FieldState(null, -1), FieldState.parse("\"none\""))
        assertEquals(FieldState(null, -1), FieldState.parse(null))
    }

    @Test fun grownOrMovedOnMeansTaken() {
        val before = FieldState.parse("\"1:0\"")
        assertTrue(FieldState.parse("\"1:1\"").tookInput(before))
        assertTrue(FieldState.parse("\"2:0\"").tookInput(before)) // next PIN box
        assertFalse(FieldState.parse("\"1:0\"").tookInput(before))
        assertFalse(FieldState.parse("\"none\"").tookInput(before))
    }
}
