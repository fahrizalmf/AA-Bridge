package dev.caraalink.wireless

import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Finding the car's address when the phone ended up as the Wi-Fi Direct group owner.
 *
 * Then Android only tells us our own address; the car's comes from its `_EasyConn._tcp` mDNS record.
 * Whether NsdManager browses the Wi-Fi Direct interface at all differs between Android versions and phone
 * makers, so on some phones that record may never arrive (UNCONFIRMED which ones: no capture yet). The
 * group is a /24 the phone itself hands out addresses in, so asking every address for the car's hello port
 * finds it in about a second whether or not mDNS works. This runs alongside mDNS, not instead of it.
 */
object CarProbe {
    /** Every other host address in [own]'s /24. */
    fun subnetHosts(own: Inet4Address): List<String> {
        val b = own.address
        val prefix = "${b[0].toInt() and 0xFF}.${b[1].toInt() and 0xFF}.${b[2].toInt() and 0xFF}."
        val self = b[3].toInt() and 0xFF
        return (1..254).filter { it != self }.map { prefix + it }
    }

    /** True when [a] and [b] share the first three octets. */
    fun sameSubnet(a: InetAddress?, b: InetAddress?): Boolean {
        if (a !is Inet4Address || b !is Inet4Address) return false
        return a.address.copyOf(3).contentEquals(b.address.copyOf(3))
    }

    /**
     * The first of [hosts] that accepts a TCP connection on [port], or null.
     * Connections are bound to [local] so they leave through the Wi-Fi Direct interface.
     */
    fun findOpenPort(
        hosts: List<String>,
        port: Int,
        local: InetAddress?,
        timeoutMs: Int = 600,
        parallel: Int = 32,
        isCancelled: () -> Boolean = { false },
    ): String? = scan(hosts, port, local, timeoutMs, parallel, isCancelled).open

    /**
     * @property open first host that accepted on the port.
     * @property alive hosts that answered "connection refused": they exist on the network, just not on that
     * port. For a head unit that never answers on the hello port, that is the clue worth logging.
     */
    data class Result(val open: String?, val alive: List<String>)

    fun scan(
        hosts: List<String>,
        port: Int,
        local: InetAddress?,
        timeoutMs: Int = 600,
        parallel: Int = 32,
        isCancelled: () -> Boolean = { false },
    ): Result {
        if (hosts.isEmpty()) return Result(null, emptyList())
        val found = AtomicReference<String?>(null)
        val alive = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val pool = Executors.newFixedThreadPool(parallel.coerceIn(1, hosts.size)) { r -> Thread(r, "car-probe").apply { isDaemon = true } }
        try {
            for (host in hosts) pool.execute {
                if (found.get() != null || isCancelled()) return@execute
                val s = Socket()
                try {
                    if (local != null) s.bind(InetSocketAddress(local, 0))
                    s.connect(InetSocketAddress(host, port), timeoutMs)
                    found.compareAndSet(null, host)
                } catch (e: java.net.ConnectException) {
                    if (e.message?.contains("refused", ignoreCase = true) == true) alive += host
                } catch (_: Exception) {
                } finally {
                    runCatching { s.close() }
                }
            }
            pool.shutdown()
            pool.awaitTermination((hosts.size / parallel.coerceAtLeast(1) + 2L) * timeoutMs + 1_000, TimeUnit.MILLISECONDS)
        } finally {
            pool.shutdownNow()
        }
        return Result(found.get(), alive.toList().sortedBy { it.substringAfterLast('.').toIntOrNull() ?: 0 })
    }

    /** Which of [ports] [host] accepts, for the log when a head unit is on the network but silent on the hello port. */
    fun openPorts(host: String, ports: List<Int>, local: InetAddress?, timeoutMs: Int = 500): List<Int> =
        ports.filter { port ->
            val s = Socket()
            try {
                if (local != null) s.bind(InetSocketAddress(local, 0))
                s.connect(InetSocketAddress(host, port), timeoutMs)
                true
            } catch (_: Exception) {
                false
            } finally {
                runCatching { s.close() }
            }
        }
}
