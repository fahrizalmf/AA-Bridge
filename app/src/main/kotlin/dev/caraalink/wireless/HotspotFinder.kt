package dev.caraalink.wireless

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import dev.caraalink.diagnostics.DiagnosticLogger
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Finds a head unit that joined the phone's own Wi-Fi hotspot.
 *
 * Some cars (CarbitLink "Android WiFi", EC_TRANSPORT_ANDROID_WIFI in docs/CarbitLink-Protocol.md) don't use
 * Wi-Fi Direct: the owner turns the phone's hotspot on and the head unit connects to it. The protocol after
 * that is the same as over Wi-Fi Direct (the car's `_EasyConn._tcp` record, hello on 10930, car connects back
 * to 10920-10922), so only finding the car differs. Two ways run side by side: mDNS, and asking every address
 * on the hotspot's subnet for the hello port. The phone can't list hotspot clients itself (Android 10+ hides
 * the ARP table), hence the probe.
 */
class HotspotFinder(
    private val context: Context,
    private val logger: DiagnosticLogger,
    /** Same-Wi-Fi mode: phone and head unit share a Wi-Fi network (a router, or the head unit's own). */
    private val sameWifi: Boolean = false,
    /** The head unit's address from the last session; tried first, so a reconnect takes a moment. */
    private val preferredHost: String? = null,
    /** A device on the hotspot that doesn't answer on the hello port (yet). Main thread. */
    private val onDeviceSeen: (host: String) -> Unit = {},
    /** The head unit, and the port it takes the hello on (from its mDNS record, or whichever answered). */
    private val onFound: (host: String, local: InetAddress?, port: Int) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    @Volatile private var reported = false
    private var nsdListener: NsdManager.DiscoveryListener? = null

    fun start() {
        if (running) return
        running = true
        reported = false
        startNsd()
        Thread({ probeLoop() }, "hotspot-finder").apply { isDaemon = true }.start()
    }

    fun stop() {
        running = false
        stopNsd()
    }

    private fun report(host: String, local: InetAddress?, how: String, port: Int = CarHello.PORT) = main.post {
        if (!running || reported) return@post
        reported = true
        logger.log("hotspot: head unit found at $host:$port by $how (our address ${local?.hostAddress})")
        stop()
        onFound(host, local, port)
    }

    private fun probeLoop() {
        var round = 0
        val diagnosed = HashSet<String>()
        val startedAt = android.os.SystemClock.elapsedRealtime()
        while (running) {
            val locals = candidates()
            // Quick checks first: the remembered head unit, then (same Wi-Fi) the network's gateway,
            // which is the head unit itself when the phone joined the head unit's own Wi-Fi.
            for (host in quickHosts()) {
                if (!running || reported) return
                val local = locals.firstOrNull { CarProbe.sameSubnet(it.second, runCatching { InetAddress.getByName(host) }.getOrNull()) }?.second
                val open = CarProbe.openPorts(host, CarHello.HELLO_PORTS, local, QUICK_TIMEOUT_MS)
                if (open.isNotEmpty()) {
                    report(host, local, if (host == preferredHost) "remembered address" else "gateway", open.first())
                    return
                }
            }
            if (round == 0 || round % 10 == 0) {
                logger.log(
                    if (locals.isEmpty()) "hotspot: no hotspot/Wi-Fi address on this phone -- is the hotspot on?"
                    else "hotspot: probing ${locals.joinToString { "${it.first} ${it.second.hostAddress}" }}",
                )
            }
            // After five minutes the whole-subnet scan runs every 30 s; the quick checks above keep going every 5 s.
            val searchingMs = android.os.SystemClock.elapsedRealtime() - startedAt
            val fullScan = searchingMs < 300_000 || round % 6 == 0
            for ((iface, local) in locals) {
                if (!running || !fullScan) break
                val result = CarProbe.scan(CarProbe.subnetHosts(local), CarHello.PORT, local, SCAN_TIMEOUT_MS, SCAN_PARALLEL) { !running || reported }
                result.open?.let {
                    report(it, local, "probe on $iface")
                    return
                }
                // Some head units take the hello on 10931 instead: look there on the devices that are present.
                for (host in result.alive) {
                    if (!running || reported) return
                    if (CarProbe.openPorts(host, listOf(10931), local, QUICK_TIMEOUT_MS).isNotEmpty()) {
                        report(host, local, "probe on $iface (port 10931)", 10931)
                        return
                    }
                }
                // Devices that refuse the hello port are on the hotspot but not answering as a head unit yet.
                // Only on the hotspot itself, and a few: a home Wi-Fi can have dozens of devices.
                if (!HotspotNet.isLikelyHotspot(iface) && locals.size > 1) continue
                // On the phone's own hotspot, anything there is most likely the head unit (a home Wi-Fi has its router).
                if (!sameWifi) result.alive.firstOrNull()?.let { seen -> main.post { if (running && !reported) onDeviceSeen(seen) } }
                for (host in result.alive.take(MAX_DIAGNOSED)) if (diagnosed.add(host)) {
                    val open = CarProbe.openPorts(host, HotspotNet.DIAGNOSTIC_PORTS, local)
                    logger.log("hotspot: $host is on $iface but not on ${CarHello.PORT}; open ports: ${open.ifEmpty { "none of ${HotspotNet.DIAGNOSTIC_PORTS}" }}")
                }
            }
            round++
            // Brisk at first, then gentler on the battery while a car is simply not there yet.
            val searching = android.os.SystemClock.elapsedRealtime() - startedAt
            Thread.sleep(if (searching < 60_000) 1_500 else 5_000)
        }
    }

    private fun quickHosts(): List<String> {
        val hosts = ArrayList<String>()
        preferredHost?.let { hosts += it }
        if (sameWifi) hosts += wifiGateways()
        return hosts.distinct()
    }

    /** Default-route gateways of the phone's Wi-Fi networks (works even when that Wi-Fi has no internet). */
    private fun wifiGateways(): List<String> = runCatching {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        cm.allNetworks.filter { cm.getNetworkCapabilities(it)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true }
            .flatMap { n -> cm.getLinkProperties(n)?.routes.orEmpty() }
            .mapNotNull { r -> (r.gateway as? Inet4Address)?.hostAddress?.takeIf { it != "0.0.0.0" } }
    }.getOrDefault(emptyList())

    /** The interface list, or -- when it hides the hotspot -- our address on the way to the remembered head unit. */
    private fun candidates(): List<Pair<String, Inet4Address>> {
        val listed = localAddresses(sameWifi)
        if (listed.isNotEmpty()) return listed
        val viaRoute = preferredHost?.let { routeLocal(it) } ?: return listed
        return listOf("hotspot (route)" to viaRoute)
    }

    companion object {
        private const val MAX_DIAGNOSED = 4
        private const val QUICK_TIMEOUT_MS = 700
        private const val SCAN_TIMEOUT_MS = 350
        private const val SCAN_PARALLEL = 64

        /** True while the phone has a hotspot (or, same-Wi-Fi mode, a Wi-Fi) address the head unit could reach. */
        fun hasLocalNetwork(sameWifi: Boolean): Boolean = localAddresses(sameWifi).isNotEmpty()

        /**
         * Hotspot (or same Wi-Fi) up, also on phones that hide the hotspot interface from apps (seen on a
         * Samsung with Android 17: the head unit answered on the hotspot while the phone listed no hotspot
         * address). Falls back to Android's own hotspot state.
         */
        fun networkUp(context: android.content.Context, sameWifi: Boolean): Boolean =
            hasLocalNetwork(sameWifi) || (!sameWifi && apEnabled(context) == true)

        /** The phone's own hotspot is on (ap0, swlan0, ...), as opposed to an ordinary Wi-Fi connection. */
        fun hotspotOn(): Boolean = localAddresses(false).any { (name, _) -> HotspotNet.isLikelyHotspot(name) }

        fun hotspotOn(context: android.content.Context): Boolean = hotspotOn() || apEnabled(context) == true

        /** Android's last "hotspot on/off" broadcast (sticky, no permission needed): true on, false off, null unknown. */
        fun apEnabled(context: android.content.Context): Boolean? = runCatching {
            val i = context.registerReceiver(null, android.content.IntentFilter("android.net.wifi.WIFI_AP_STATE_CHANGED"))
                ?: return@runCatching null
            when (i.getIntExtra("wifi_state", -1)) {
                13, 12 -> true // enabled, enabling
                11, 10, 14 -> false // disabled, disabling, failed
                else -> null
            }
        }.getOrNull()

        /**
         * The phone's own address on the way to [host], from the routing table (nothing is sent): our hotspot
         * address when the interface list hides it.
         */
        fun routeLocal(host: String): Inet4Address? = runCatching {
            java.net.DatagramSocket().use { s ->
                s.connect(InetAddress.getByName(host), CarHello.PORT)
                (s.localAddress as? Inet4Address)?.takeIf { !it.isAnyLocalAddress && HotspotNet.isHotspotCandidate("route", it.hostAddress ?: "") }
            }
        }.getOrNull()

        fun localAddresses(sameWifi: Boolean): List<Pair<String, Inet4Address>> = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { i -> i.inetAddresses.toList().filterIsInstance<Inet4Address>().map { i.name to it } }
                .filter { (name, addr) -> HotspotNet.isHotspotCandidate(name, addr.hostAddress ?: "") }
                // Hotspot mode looks at the hotspot interface first; same-Wi-Fi mode at the Wi-Fi client first.
                .sortedBy { (name, _) -> if (HotspotNet.isLikelyHotspot(name) != sameWifi) 0 else 1 }
        }.getOrDefault(emptyList())
    }

    private fun startNsd() {
        val nsd = context.getSystemService(NsdManager::class.java) ?: return
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) = logger.log("hotspot: mDNS browsing $type")
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, code: Int) = logger.log("hotspot: mDNS start failed: $code")
            override fun onStopDiscoveryFailed(type: String, code: Int) {}
            override fun onServiceLost(s: NsdServiceInfo) {}

            @Suppress("DEPRECATION")
            override fun onServiceFound(s: NsdServiceInfo) {
                logger.log("hotspot: mDNS saw '${s.serviceName}'")
                nsd.resolveService(s, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(s: NsdServiceInfo, code: Int) = logger.log("hotspot: mDNS resolve failed: $code")
                    override fun onServiceResolved(s: NsdServiceInfo) {
                        val host = (s.host as? Inet4Address)?.hostAddress ?: return
                        val local = candidates().firstOrNull { CarProbe.sameSubnet(it.second, s.host) }?.second
                        // The port in its record is where it takes the hello -- not always 10930.
                        val port = s.port.takeIf { it in 1..65535 } ?: CarHello.PORT
                        logger.log("hotspot: mDNS '${s.serviceName}' at $host:$port")
                        report(host, local, "mDNS", port)
                    }
                })
            }
        }
        nsdListener = l
        runCatching { nsd.discoverServices("_EasyConn._tcp.", NsdManager.PROTOCOL_DNS_SD, l) }
            .onFailure { logger.log("hotspot: mDNS unavailable: $it") }
    }

    private fun stopNsd() {
        val l = nsdListener ?: return
        nsdListener = null
        runCatching { context.getSystemService(NsdManager::class.java)?.stopServiceDiscovery(l) }
    }

}
