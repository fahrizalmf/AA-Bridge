package dev.caraalink.video

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class OddEvenTest {
    @Test
    fun oddDatesAreGanjilEvenDatesGenap() {
        assertTrue(OddEven.isOdd(1))
        assertTrue(OddEven.isOdd(31))
        assertFalse(OddEven.isOdd(16))
        assertFalse(OddEven.isOdd(30))
    }

    @Test
    fun todayReadsTheDayOfMonth() {
        val c = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 17) }
        assertTrue(OddEven.today(c))
        c.set(Calendar.DAY_OF_MONTH, 16)
        assertFalse(OddEven.today(c))
    }
}
