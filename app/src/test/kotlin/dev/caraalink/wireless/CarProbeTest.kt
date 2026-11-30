package dev.caraalink.wireless

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

class CarProbeTest {
    private fun ip(s: String) = InetAddress.getByName(s) as Inet4Address

    @Test
    fun subnetSkipsOurOwnAddress() {
        val hosts = CarProbe.subnetHosts(ip("192.168.49.1"))
        assertEquals(253, hosts.size)
        assertEquals("192.168.49.2", hosts.first())
        assertEquals("192.168.49.254", hosts.last())
        assertFalse("192.168.49.1" in hosts)
    }

    @Test
    fun sameSubnetComparesThreeOctets() {
        assertTrue(CarProbe.sameSubnet(ip("192.168.49.1"), ip("192.168.49.77")))
        assertFalse(CarProbe.sameSubnet(ip("192.168.49.1"), ip("192.168.1.77")))
        assertFalse(CarProbe.sameSubnet(null, ip("192.168.49.1")))
    }

    @Test
    fun findsTheHostThatAccepts() {
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) { while (!server.isClosed) runCatching { server.accept().close() } }
        // 127.0.0.2..4 listen nowhere on that port; 127.0.0.1 does.
        val found = CarProbe.findOpenPort(listOf("127.0.0.2", "127.0.0.3", "127.0.0.1", "127.0.0.4"), server.localPort, null, timeoutMs = 300, parallel = 4)
        assertEquals("127.0.0.1", found)
        server.close()
    }

    @Test
    fun nothingListeningGivesNullQuickly() {
        val port = ServerSocket(0).use { it.localPort }
        val start = System.currentTimeMillis()
        assertNull(CarProbe.findOpenPort(listOf("127.0.0.1", "127.0.0.2"), port, null, timeoutMs = 300))
        assertTrue(System.currentTimeMillis() - start < 3_000)
    }
}
