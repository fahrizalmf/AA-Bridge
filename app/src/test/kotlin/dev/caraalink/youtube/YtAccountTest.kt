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
}
