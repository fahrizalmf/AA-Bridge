package dev.caraalink.link

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SocketTransportTest {
    @Test
    fun acceptsOnlyTheWifiDirectInterface() {
        assertTrue(SocketTransport.acceptsInterface("p2p-wlan0-0"))
        assertFalse(SocketTransport.acceptsInterface("wlan0"))
        assertFalse(SocketTransport.acceptsInterface("lo"))
        assertFalse(SocketTransport.acceptsInterface(null))
    }

    @Test
    fun acceptsTheWifiDirectSubnetWhateverTheInterfaceIsCalled() {
        assertTrue(SocketTransport.acceptsInterface(null, "192.168.49.23"))
        assertTrue(SocketTransport.acceptsInterface("wlan1", "192.168.49.1"))
        assertFalse(SocketTransport.acceptsInterface("wlan0", "192.168.1.5"))
    }

    @Test
    fun hotspotModeLetsInOnlyTheHeadUnitOrOurHotspotAddress() {
        try {
            assertFalse(SocketTransport.acceptsHotspot("192.168.43.1", "192.168.43.77"))
            SocketTransport.hotspotLocal = "192.168.43.1"
            SocketTransport.hotspotPeer = "192.168.43.77"
            assertTrue(SocketTransport.acceptsHotspot("192.168.43.1", "192.168.43.50"))
            assertTrue(SocketTransport.acceptsHotspot(null, "192.168.43.77"))
            assertFalse("home Wi-Fi stays shut", SocketTransport.acceptsHotspot("192.168.1.20", "192.168.1.9"))
        } finally {
            SocketTransport.hotspotLocal = null
            SocketTransport.hotspotPeer = null
        }
    }
}
