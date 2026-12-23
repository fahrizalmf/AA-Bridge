package dev.caraalink.wireless

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarBluetoothTest {
    @Test
    fun theLearnedHeadUnitCountsWhateverItCallsItself() {
        assertTrue(CarBluetooth.isCar("AA:BB", 0x0404, setOf("AA:BB")))
    }

    @Test
    fun beforeLearningCarAudioAndHandsFreeCount() {
        assertTrue(CarBluetooth.isCar("AA:BB", CarBluetooth.CLASS_CAR_AUDIO, emptySet()))
        assertTrue(CarBluetooth.isCar("AA:BB", CarBluetooth.CLASS_HANDSFREE, emptySet()))
    }

    @Test
    fun headphonesAndWatchesNeverCount() {
        assertFalse(CarBluetooth.isCar("CC:DD", 0x0418, emptySet())) // headphones
        assertFalse(CarBluetooth.isCar("CC:DD", 0x0704, emptySet())) // wristwatch
        assertFalse(CarBluetooth.isCar("CC:DD", null, emptySet()))
    }

    @Test
    fun onceTheCarIsLearnedAnotherHandsFreeKitDoesNot() {
        assertFalse(CarBluetooth.isCar("CC:DD", CarBluetooth.CLASS_HANDSFREE, setOf("AA:BB")))
        assertTrue(CarBluetooth.isCar("CC:DD", CarBluetooth.CLASS_CAR_AUDIO, setOf("AA:BB")))
    }
}
