package dev.caraalink.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarKeysTest {
    @Test
    fun homeAndBackNeverBecomeMediaKeys() {
        val learned = mapOf(CarKeys.KEY_HOME to MediaAction.NEXT)
        assertNull(CarKeys.resolve(CarKeys.KEY_HOME, learned))
        assertNull(CarKeys.resolve(CarKeys.KEY_BACK, emptyMap()))
    }

    @Test
    fun androidMediaCodesWorkWithoutTeaching() {
        assertEquals(MediaAction.NEXT, CarKeys.resolve(87, emptyMap()))
        assertEquals(MediaAction.PREVIOUS, CarKeys.resolve(88, emptyMap()))
        assertNull(CarKeys.resolve(1047, emptyMap()))
    }

    @Test
    fun taughtCodesWinOverDefaults() {
        val learned = mapOf(87 to MediaAction.PREVIOUS, 1047 to MediaAction.NEXT)
        assertEquals(MediaAction.PREVIOUS, CarKeys.resolve(87, learned))
        assertEquals(MediaAction.NEXT, CarKeys.resolve(1047, learned))
    }

    @Test
    fun storedFormRoundTripsAndSkipsJunk() {
        val map = mapOf(1048 to MediaAction.PREVIOUS, 1047 to MediaAction.NEXT)
        assertEquals("1047=NEXT,1048=PREVIOUS", CarKeys.encode(map))
        assertEquals(map, CarKeys.decode(CarKeys.encode(map)))
        assertEquals(mapOf(5 to MediaAction.PLAY_PAUSE), CarKeys.decode("x=NEXT,5=PLAY_PAUSE,6=FLY,,7"))
        assertEquals(emptyMap<Int, MediaAction>(), CarKeys.decode(null))
    }

    @Test
    fun bindingReplacesTheOldCodeForThatAction() {
        val before = mapOf(1047 to MediaAction.NEXT, 1048 to MediaAction.PREVIOUS)
        assertEquals(mapOf(1048 to MediaAction.PREVIOUS, 1050 to MediaAction.NEXT), CarKeys.bind(before, 1050, MediaAction.NEXT))
        // Rebinding a code to another action moves it.
        assertEquals(mapOf(1047 to MediaAction.PREVIOUS), CarKeys.bind(before, 1047, MediaAction.PREVIOUS))
    }

    @Test
    fun aDownAndUpPairCountsOnce() {
        val d = KeyDebouncer(350)
        assertTrue(d.accept(1047, 1_000))
        assertFalse(d.accept(1047, 1_100))
        assertTrue(d.accept(1047, 1_500))
        assertTrue(d.accept(1048, 1_510))
    }

    @Test
    fun learnerBindsTheNextKeyOnlyOnce() {
        CarKeyLearner.cancel()
        assertNull(CarKeyLearner.offer(1047, 0))
        CarKeyLearner.start(MediaAction.NEXT, nowMs = 1_000, timeoutMs = 5_000)
        assertTrue(CarKeyLearner.isLearning(1_001))
        assertNull("Home is refused", CarKeyLearner.offer(CarKeys.KEY_HOME, 1_100))
        assertEquals(CarKeyLearner.Learned(1047, MediaAction.NEXT), CarKeyLearner.offer(1047, 1_200))
        assertNull(CarKeyLearner.offer(1048, 1_300))
        assertEquals(1048 to 1_300L, CarKeyLearner.lastKey)
    }

    @Test
    fun learnerExpires() {
        CarKeyLearner.start(MediaAction.PREVIOUS, nowMs = 0, timeoutMs = 100)
        assertNull(CarKeyLearner.offer(1048, 200))
        assertFalse(CarKeyLearner.isLearning(201))
    }
}
