package dev.caraalink.video

import java.util.Calendar

/** Jakarta's odd-even plate rule, as the car Home shows it: an odd date is "Ganjil", an even one "Genap". */
object OddEven {
    fun isOdd(dayOfMonth: Int) = dayOfMonth % 2 == 1

    fun today(calendar: Calendar = Calendar.getInstance()) = isOdd(calendar.get(Calendar.DAY_OF_MONTH))
}
