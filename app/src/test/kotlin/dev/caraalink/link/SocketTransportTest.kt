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

    @Test
    fun whileLookingAHeadUnitThatConnectsFirstOnTheLocalNetworkIsLetIn() {
        assertTrue(SocketTransport.acceptsHotspot("10.27.183.1", "10.27.183.144", open = true))
        assertTrue(SocketTransport.acceptsHotspot("192.168.43.1", "192.168.43.77", open = true))
        assertFalse("not while hotspot mode is off", SocketTransport.acceptsHotspot("10.27.183.1", "10.27.183.144", open = false))
        assertFalse("never from a public address", SocketTransport.acceptsHotspot("10.27.183.1", "8.8.8.8", open = true))
    }

    @Test
    fun privateAddresses() {
        assertTrue(SocketTransport.isPrivateV4("172.20.10.2"))
        assertTrue(SocketTransport.isPrivateV4("/192.168.1.4"))
        assertFalse(SocketTransport.isPrivateV4("172.32.0.1"))
        assertFalse(SocketTransport.isPrivateV4("fe80::1"))
        assertFalse(SocketTransport.isPrivateV4(null))
    }
}
