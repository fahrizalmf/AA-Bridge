package dev.caraalink.wireless

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket

class HotspotNetTest {
    @Test
    fun hotspotInterfacesAreCandidates() {
        assertTrue(HotspotNet.isHotspotCandidate("ap0", "10.122.45.1"))
        assertTrue(HotspotNet.isHotspotCandidate("swlan0", "192.168.43.1"))
        assertTrue(HotspotNet.isHotspotCandidate("wlan1", "172.20.10.1"))
        assertTrue("some phones run the hotspot on wlan0", HotspotNet.isHotspotCandidate("wlan0", "192.168.1.20"))
    }

    @Test
    fun mobileDataVpnAndWifiDirectAreNot() {
        assertFalse(HotspotNet.isHotspotCandidate("rmnet_data0", "10.33.1.5"))
        assertFalse(HotspotNet.isHotspotCandidate("ccmni1", "10.10.10.10"))
        assertFalse(HotspotNet.isHotspotCandidate("tun0", "10.8.0.2"))
        assertFalse(HotspotNet.isHotspotCandidate("p2p-wlan0-0", "192.168.49.1"))
        assertFalse(HotspotNet.isHotspotCandidate("ap0", "100.64.1.1"))
        assertFalse(HotspotNet.isHotspotCandidate("ap0", "fe80::1"))
    }

    @Test
    fun likelyHotspotNames() {
        assertTrue(HotspotNet.isLikelyHotspot("ap0"))
        assertTrue(HotspotNet.isLikelyHotspot("swlan0"))
        assertFalse(HotspotNet.isLikelyHotspot("wlan0"))
    }

    @Test
    fun scanReportsHostsThatRefuseAsAlive() {
        val loop = InetAddress.getByName("127.0.0.1")
        val port = ServerSocket(0, 50, loop).use { it.localPort } // closed again: 127.0.0.1 now refuses
        val result = CarProbe.scan(listOf("127.0.0.1"), port, null, timeoutMs = 300)
        assertEquals(null, result.open)
        assertEquals(listOf("127.0.0.1"), result.alive)
    }
}
