package dev.caraalink.link

import android.os.Process
import dev.caraalink.diagnostics.DiagnosticLogger
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** What [CarSession] needs from a link to the car, USB or WiFi. */
interface CarTransport {
    fun stop(reason: String = "stopped")
}

/**
 * Over Wi-Fi Direct the car connects to plain TCP ports on the phone, with the same framing as the ADB streams.
 * Callbacks run under one lock so the channels see the single-threaded order AdbTransport gives them.
 */
class SocketTransport(
    private val logger: DiagnosticLogger,
    private val handlerFor: (service: String) -> AdbTransport.StreamHandler?,
    private val onClosed: (reason: String) -> Unit,
) : CarTransport {

    private val running = AtomicBoolean(false)
    private val servers = CopyOnWriteArrayList<ServerSocket>()
    private val streams = CopyOnWriteArrayList<SocketStream>()
    private val nextId = AtomicInteger(1)
    private val dispatch = Any()

    fun start() {
        if (!running.compareAndSet(false, true)) return
        for (port in PORTS) {
            val server = try {
                ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(port)) }
            } catch (e: IOException) {
                logger.log("listen on $port failed: ${e.message}")
                continue
            }
            servers += server
            thread(name = "SocketTransport-accept-$port", isDaemon = true) { acceptLoop(server, port) }
        }
        listening = servers.isNotEmpty()
        logger.log("listening on ${servers.joinToString { it.localPort.toString() }}")
        thread(name = "SocketTransport-watchdog", isDaemon = true) { watchdog() }
    }

    /** Last time anything arrived from the car, on any connection. */
    @Volatile private var lastRx = 0L

    /**
     * Notices a head unit that is gone (switched off, out of Wi-Fi range) even when its sockets never report
     * it: a car that loses power sends no goodbye, and the phone can sit on those connections for minutes,
     * with YouTube and music playing on. Once the car has gone quiet, it is asked on the network whether it
     * is still there; two unanswered asks in a row, or the phone's own network gone, end the session.
     */
    private fun watchdog() {
        var unanswered = 0
        while (running.get()) {
            try { Thread.sleep(WATCH_MS) } catch (_: InterruptedException) { return }
            val pxc = streams.firstOrNull { it.socket.localPort == PXC_PORT && !it.closed }
            if (pxc == null) {
                unanswered = 0
                continue
            }
            val local = pxc.socket.localAddress
            val peer = pxc.socket.inetAddress ?: continue
            if (runCatching { java.net.NetworkInterface.getByInetAddress(local) }.getOrNull() == null) {
                logger.log("watchdog: the phone's network (${local?.hostAddress}) is gone")
                stop("phone's Wi-Fi / hotspot went away")
                return
            }
            val quietMs = android.os.SystemClock.elapsedRealtime() - lastRx
            if (quietMs < QUIET_MS) {
                unanswered = 0
                continue
            }
            // Also a ping, in case the car ignores connection attempts on a closed port instead of refusing them.
            if (answers(peer, local) || runCatching { peer.isReachable(1_500) }.getOrDefault(false)) {
                unanswered = 0
            } else {
                unanswered++
                logger.log("watchdog: head unit ${peer.hostAddress} quiet ${quietMs / 1000}s and not answering ($unanswered)")
                if (unanswered >= 2) {
                    stop("head unit gone (switched off or out of range)")
                    return
                }
            }
        }
    }

    /** True when something at [peer] answers a connection attempt, even with a refusal: the car is still on. */
    private fun answers(peer: java.net.InetAddress, local: java.net.InetAddress?): Boolean {
        val probe = Socket()
        return try {
            if (local != null) probe.bind(InetSocketAddress(local, 0))
            probe.connect(InetSocketAddress(peer, PROBE_PORT), PROBE_TIMEOUT_MS)
            true
        } catch (e: java.net.ConnectException) {
            // "Connection refused" comes from the car itself; "no route"/"unreachable" means it isn't there.
            val msg = e.message.orEmpty()
            !(msg.contains("EHOSTUNREACH") || msg.contains("ENETUNREACH") || msg.contains("unreachable", ignoreCase = true) || msg.contains("No route", ignoreCase = true))
        } catch (e: IOException) {
            false
        } finally {
            runCatching { probe.close() }
        }
    }

    override fun stop(reason: String) {
        if (!running.compareAndSet(true, false)) return
        listening = false
        logger.log("stopping: $reason")
        servers.forEach { runCatching { it.close() } }
        streams.forEach { it.close() }
        onClosed(reason)
    }

    private fun acceptLoop(server: ServerSocket, port: Int) {
        while (running.get()) {
            val socket = try { server.accept() } catch (e: IOException) { break }
            val iface = runCatching { java.net.NetworkInterface.getByInetAddress(socket.localAddress)?.name }.getOrNull()
            if (!acceptsInterface(iface, socket.localAddress?.hostAddress) && !acceptsHotspot(socket.localAddress?.hostAddress, socket.inetAddress?.hostAddress)) {
                logger.log("refused tcp:$port from ${socket.remoteSocketAddress} on $iface")
                runCatching { socket.close() }
                continue
            }
            val remote = socket.inetAddress?.hostAddress
            if (lanOpen && remote != null && hotspotPeer != remote && !acceptsInterface(iface, socket.localAddress?.hostAddress)) {
                logger.log("head unit connected by itself from $remote (on ${socket.localAddress?.hostAddress})")
                hotspotPeer = remote
                hotspotLocal = socket.localAddress?.hostAddress
                onLanCar?.invoke(remote, hotspotLocal)
            }
            socket.tcpNoDelay = true
            // Wireless hardening: keepalive notices a vanished head unit even when nothing is being sent, and a
            // bigger send buffer rides out short Wi-Fi stalls instead of blocking the video encoder.
            runCatching { socket.keepAlive = true }
            runCatching { socket.sendBufferSize = SEND_BUFFER_BYTES }
            tuneForQuickDeathNotice(socket)
            val handler = handlerFor("tcp:$port")
            logger.log("car connected to tcp:$port from ${socket.remoteSocketAddress}")
            accepted++
            if (handler == null) {
                runCatching { socket.close() }
                continue
            }
            lastRx = android.os.SystemClock.elapsedRealtime()
            val stream = SocketStream(nextId.getAndIncrement(), socket)
            streams += stream
            thread(name = "SocketTransport-read-$port", isDaemon = true) {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
                readLoop(stream, handler, port)
            }
        }
    }

    private fun readLoop(stream: SocketStream, handler: AdbTransport.StreamHandler, port: Int) {
        synchronized(dispatch) { handler.onOpen(stream) }
        val buf = ByteArray(64 * 1024)
        var reads = 0
        var reason = "car closed tcp:$port"
        try {
            val input = stream.socket.getInputStream()
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                lastRx = android.os.SystemClock.elapsedRealtime()
                if (reads++ < 2) logger.logBytes("RX tcp:$port", buf, n)
                synchronized(dispatch) { handler.onData(stream, buf.copyOf(n)) }
            }
        } catch (e: IOException) {
            reason = "read failed on tcp:$port: ${e.message}"
        }
        logger.log(reason)
        stream.close()
        streams -= stream
        synchronized(dispatch) { handler.onClose(stream) }
        if (port == PXC_PORT) stop(reason)
    }

    inner class SocketStream(override val localId: Int, val socket: Socket) : MirrorStream {
        private val queue = LinkedBlockingQueue<Queued>()
        @Volatile override var closed = false
            private set

        private val writer = thread(name = "SocketTransport-write-$localId", isDaemon = true) {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
            try {
                val out = socket.getOutputStream()
                while (!closed) {
                    out.write(queue.take().bytes)
                }
            } catch (_: InterruptedException) {
            } catch (e: IOException) {
                logger.log("write failed on stream $localId: ${e.message}")
                close()
            }
        }

        override fun write(data: ByteArray) {
            if (closed) return
            queue.offer(Queued(data))
        }

        override fun backlogAgeMs() = queue.peek()?.ageMs() ?: 0L

        override fun clearBacklog() = queue.clear()

        fun close() {
            if (closed) return
            closed = true
            writer.interrupt()
            // RST instead of FIN: the head unit learns at once that this session is over, instead of
            // waiting on a connection that will never send again (it then needs its Wi-Fi switched off and on).
            runCatching { socket.setSoLinger(true, 0) }
            runCatching { socket.close() }
        }
    }

    companion object {
        /**
         * The car only reaches us over Wi-Fi Direct; anyone on the phone's other networks is refused.
         * Interface names differ by phone maker and getByInetAddress can return null, so an address on
         * Android's Wi-Fi Direct group subnet (192.168.49.0/24) counts too.
         */
        internal fun acceptsInterface(name: String?, localAddress: String? = null): Boolean =
            name?.startsWith("p2p") == true || localAddress?.startsWith("192.168.49.") == true

        /**
         * Hotspot mode: the head unit joined the phone's own hotspot, so it reaches us on the hotspot
         * interface, not Wi-Fi Direct. Only that address of ours, or the head unit we found, is let in.
         */
        /**
         * Linux keeps a dead TCP connection "open" for up to ~15 minutes while it retries, so a Wi-Fi drop
         * went unnoticed and nothing reconnected. Keepalive probes after 4 s of silence (every 2 s, 3 tries)
         * and a 12 s limit on unacknowledged video make a dead link fail within seconds.
         */
        private fun tuneForQuickDeathNotice(socket: Socket) {
            val pfd = runCatching { android.os.ParcelFileDescriptor.fromSocket(socket) }.getOrNull() ?: return
            try {
                val fd = pfd.fileDescriptor
                val tcp = android.system.OsConstants.IPPROTO_TCP
                runCatching { android.system.Os.setsockoptInt(fd, tcp, TCP_KEEPIDLE, 4) }
                runCatching { android.system.Os.setsockoptInt(fd, tcp, TCP_KEEPINTVL, 2) }
                runCatching { android.system.Os.setsockoptInt(fd, tcp, TCP_KEEPCNT, 3) }
                runCatching { android.system.Os.setsockoptInt(fd, tcp, TCP_USER_TIMEOUT, 12_000) }
            } finally {
                runCatching { pfd.close() }
            }
        }

        // Linux values (netinet/tcp.h); not all are exposed by OsConstants on every Android version.
        private const val TCP_KEEPIDLE = 4
        private const val TCP_KEEPINTVL = 5
        private const val TCP_KEEPCNT = 6
        private const val TCP_USER_TIMEOUT = 18

        /** About half a second of 8 Mbit/s video. */
        private const val SEND_BUFFER_BYTES = 512 * 1024

        @Volatile var hotspotLocal: String? = null
        @Volatile var hotspotPeer: String? = null

        /**
         * Hotspot / same-Wi-Fi mode is on: a head unit on the phone's local network may connect before we
         * have found it. Many head units do exactly that the moment they join the hotspot, and turning them
         * away made them wait until their Wi-Fi was switched off and on again.
         */
        @Volatile var lanOpen = false

        /** A head unit that connected by itself on the local network (see [lanOpen]); the service picks it up. */
        @Volatile var onLanCar: ((remote: String, local: String?) -> Unit)? = null

        internal fun acceptsHotspot(localAddress: String?, remoteAddress: String?, open: Boolean = lanOpen): Boolean {
            val local = hotspotLocal
            val peer = hotspotPeer
            if ((local != null && localAddress == local) || (peer != null && remoteAddress == peer)) return true
            // Not found yet, or found at an old address (the hotspot restarted on a new subnet): anyone on the
            // phone's own local network, both ends on private addresses.
            return open && isPrivateV4(localAddress) && isPrivateV4(remoteAddress)
        }

        /** 10/8, 172.16/12 or 192.168/16: a home or hotspot network, never the mobile data side. */
        internal fun isPrivateV4(address: String?): Boolean {
            val p = address?.removePrefix("/")?.split('.')?.mapNotNull { it.toIntOrNull() } ?: return false
            if (p.size != 4 || p.any { it !in 0..255 }) return false
            return p[0] == 10 || (p[0] == 172 && p[1] in 16..31) || (p[0] == 192 && p[1] == 168)
        }

        const val PXC_PORT = 10922
        private const val WATCH_MS = 2_000L
        /** The car pulls video frames many times a second; this long with nothing from it is worth a check. */
        private const val QUIET_MS = 4_000L
        private const val PROBE_PORT = 10930
        private const val PROBE_TIMEOUT_MS = 2_500
        val PORTS = listOf(PXC_PORT, 10921, 10920)

        @Volatile
        var listening = false
            private set

        /** Connections the car opened; the hello fallback waits on it. */
        @Volatile
        var accepted = 0
    }
}
