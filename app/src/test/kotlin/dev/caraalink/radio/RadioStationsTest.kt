package dev.caraalink.radio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RadioStationsTest {
    @Test
    fun favouritesRoundTripWithCommasAndColonsInNames() {
        val s = Station("uuid-1", "Prambors FM, Jakarta: Hits", "https://stream.example/prambors?x=1", "pop, top 40", 128, "https://img.example/logo.png")
        assertEquals(s, RadioStations.decode(RadioStations.encode(s)))
    }

    @Test
    fun junkDecodesToNothing() {
        assertNull(RadioStations.decode(null))
        assertNull(RadioStations.decode("only-one-part"))
    }

    @Test
    fun oldEntriesWithoutTagsStillDecode() {
        val raw = listOf("id", "Name", "http://u").joinToString("\u001F")
        assertEquals(Station("id", "Name", "http://u", "", 0), RadioStations.decode(raw))
    }
}
