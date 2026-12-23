package dev.caraalink.youtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class YtAccountTest {
    @Test
    fun darkThemeIsAddedWithoutLosingOtherPrefs() {
        assertEquals("f6=400", YtAccount.withDarkTheme(null))
        assertEquals("hl=id&gl=ID&f6=400", YtAccount.withDarkTheme("hl=id&gl=ID"))
    }

    @Test
    fun aThemeTheOwnerPickedIsKept() {
        assertNull(YtAccount.withDarkTheme("f6=80000&hl=id"))
    }

    @Test
    fun byDayTheDarkFlagComesOutAndTheRestStays() {
        assertEquals("hl=id&gl=ID", YtAccount.withoutDarkTheme("hl=id&f6=400&gl=ID"))
        assertEquals("", YtAccount.withoutDarkTheme("f6=400"))
        assertNull(YtAccount.withoutDarkTheme("hl=id"))
        assertNull(YtAccount.withoutDarkTheme(null))
    }
}
