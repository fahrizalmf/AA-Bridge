package dev.caraalink.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ButtonLearnerTest {
    @Test
    fun theSameSignalOnTwoPressesIsLearned() {
        val l = ButtonLearner()
        l.start(MediaAction.NEXT, nowMs = 0)
        assertTrue(l.offer("pxc:00010500:{\"key\":3}", 1_000).firstPress)
        assertEquals(MediaAction.NEXT, l.offer("pxc:00010500:{\"key\":3}", 2_000).learned)
        assertFalse(l.isLearning(2_001))
    }

    @Test
    fun downAndUpOfOnePressCountOnce() {
        val l = ButtonLearner()
        l.start(MediaAction.PREVIOUS, nowMs = 0)
        l.offer("key:1050", 1_000)
        assertNull(l.offer("key:1050", 1_100).learned)
        assertEquals(MediaAction.PREVIOUS, l.offer("key:1050", 1_900).learned)
    }

    @Test
    fun backgroundTrafficBeforeTeachingNeverCounts() {
        val l = ButtonLearner()
        l.offer("pxc:00010460:{\"bluetooth\":4130}", 0)
        l.start(MediaAction.NEXT, nowMs = 5_000)
        assertNull(l.offer("pxc:00010460:{\"bluetooth\":4130}", 6_000).learned)
        assertNull(l.offer("pxc:00010460:{\"bluetooth\":4130}", 8_000).learned)
        assertTrue(l.isLearning(8_001))
    }

    @Test
    fun aSignalThatNeverRepeatsIsNotLearned() {
        val l = ButtonLearner()
        l.start(MediaAction.NEXT, nowMs = 0)
        assertNull(l.offer("pxc:00010700:a", 1_000).learned)
        assertNull(l.offer("pxc:00010700:b", 2_000).learned)
        assertEquals(MediaAction.NEXT, l.offer("bt:87", 2_500).learned ?: l.offer("bt:87", 3_500).learned)
    }

    @Test
    fun homeAndBackCannotBeTaught() {
        val l = ButtonLearner()
        l.start(MediaAction.NEXT, nowMs = 0)
        l.offer(ButtonIds.key(CarKeys.KEY_HOME), 1_000)
        assertNull(l.offer(ButtonIds.key(CarKeys.KEY_HOME), 2_000).learned)
    }

    @Test
    fun timestampsInMessagesDoNotMakeEveryMessageNew() {
        val a = ButtonIds.pxc(0x10500, """{"key":87,"time":1797408247005}""".toByteArray())
        val b = ButtonIds.pxc(0x10500, """{"key":87,"time":1797408263108}""".toByteArray())
        assertEquals(a, b)
    }

    @Test
    fun defaultsAndTaughtButtonsResolve() {
        assertEquals(MediaAction.NEXT, ButtonIds.resolve("bt:87", emptyMap()))
        assertEquals(MediaAction.PREVIOUS, ButtonIds.resolve("key:88", emptyMap()))
        assertEquals(MediaAction.NEXT, ButtonIds.resolve("ev5:3", mapOf("ev5:3" to MediaAction.NEXT)))
        assertNull(ButtonIds.resolve(ButtonIds.key(CarKeys.KEY_BACK), mapOf(ButtonIds.key(CarKeys.KEY_BACK) to MediaAction.NEXT)))
    }

    @Test
    fun taughtButtonsSurviveStorage() {
        val map = mapOf("pxc:00010500:{\"a\":1,\"b\":2}" to MediaAction.NEXT, "key:1050" to MediaAction.PREVIOUS)
        assertEquals(map, ButtonIds.decode(ButtonIds.encode(map)))
        assertEquals(mapOf("key:1050" to MediaAction.NEXT), ButtonIds.bind(map, "key:1050", MediaAction.NEXT))
    }
}
