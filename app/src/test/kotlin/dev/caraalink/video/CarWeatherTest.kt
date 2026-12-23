package dev.caraalink.video

import dev.caraalink.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class CarWeatherTest {
    private val sample = """
        {"current":{"time":"2026-12-23T15:00","temperature_2m":26.4,"weather_code":2,"is_day":1},
         "daily":{"time":["2026-12-23","2026-12-24","2026-12-25","2026-12-26","2026-12-27"],
                  "weather_code":[2,61,3,95,0],"temperature_2m_max":[31.2,30.6,31.0,29.5,32.4]}}
    """.trimIndent()

    @Test
    fun nowAndTheNextFourDays() {
        val r = CarWeather.parse(sample, "Jakarta", 0L)
        assertEquals(26, r.temp)
        assertEquals(2, r.code)
        // 24 Dec 2026 is a Thursday (4) .. 27 Dec a Sunday (7).
        assertEquals(listOf(4, 5, 6, 7), r.days.map { it.dayOfWeek })
        assertEquals(listOf(31, 31, 30, 32), r.days.map { it.max })
        assertEquals(61, r.days[0].code)
    }

    @Test
    fun nightIsRead() {
        assertFalse(CarWeather.parse(sample.replace("\"is_day\":1", "\"is_day\":0"), null, 0L).isDay)
    }

    @Test
    fun weatherCodesToWords() {
        assertEquals(R.string.car_wx_partly, CarWeather.labelRes(2))
        assertEquals(R.string.car_wx_rain, CarWeather.labelRes(63))
        assertEquals(R.string.car_wx_storm, CarWeather.labelRes(95))
    }
}
