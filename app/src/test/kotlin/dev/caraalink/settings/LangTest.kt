package dev.caraalink.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LangTest {
    @Test
    fun choicesToLocales() {
        assertEquals("en-US", Lang.localeFor(Lang.ENGLISH)?.toLanguageTag())
        assertEquals("id-ID", Lang.localeFor(Lang.INDONESIAN)?.toLanguageTag())
        assertNull("the phone's own language", Lang.localeFor(Lang.SYSTEM))
        assertNull(Lang.localeFor("something else"))
    }
}
