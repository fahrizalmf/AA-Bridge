package dev.caraalink.wireless

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pDeviceList
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import dev.caraalink.diagnostics.DiagnosticLogger
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Wi-Fi Direct to the car: scan, push-button connect, and the car's address once the group forms.
 * [close] never removes the group, so a scan-only user can't drop the service's connection.
 */
@SuppressLint("MissingPermission")
class WirelessLink(
    private val context: Context,
    private val logger: DiagnosticLogger,
    private val listener: Listener,
) {
    interface Listener {
        fun onPeers(peers: List<NearbyDevice>)
        fun onCarReachable(host: String, local: InetAddress?)
        fun onGroupLost()
        fun onWifiOff()
        /** WifiP2pManager.connect() was refused (BUSY, ERROR, ...); the caller decides whether to scan again. */
        fun onConnectFailed(reason: Int) {}
    }

    private val main = Handler(Looper.getMainLooper())
    private val manager = context.getSystemService(WifiP2pManager::class.java)
    private val channel = manager.initialize(context, Looper.getMainLooper(), null)
    private val nsd = context.getSystemService(NsdManager::class.java)
    private var nsdListener: NsdManager.DiscoveryListener? = null
    private val seen = HashMap<String, WifiP2pDevice>()
    private var scanning = false
    private var closed = false
    private var groupFormed = false
    @Volatile private var probing = false
    /** One onCarReachable per group, whichever of mDNS and the subnet probe answers first. */
    @Volatile private var carReported = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            if (closed) return
            when (intent.action) {
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION ->
                    if (intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1) != WifiP2pManager.WIFI_P2P_STATE_ENABLED) {
                        logger.log("Wi-Fi Direct off")
                        listener.onWifiOff()
                    }
                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> manager.requestPeers(channel, ::onPeerList)
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> manager.requestConnectionInfo(channel, ::onConnectionInfo)
            }
        }
    }

    private val rescan = object : Runnable {
        override fun run() {
            if (!scanning || closed) return
            manager.discoverPeers(channel, logged("scan"))
            main.postDelayed(this, RESCAN_MS)
        }
    }

    init {
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter)
        }
    }

    /** Scans now and again every 8 s until [connect] or [close]. */
    fun scan() {
        if (scanning || closed) return
        scanning = true
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2 && !locationOn()) {
            // Up to Android 12, Wi-Fi Direct scans silently find nothing while Location is switched off.
            logger.log("Location is off: Android ${Build.VERSION.RELEASE} needs it on for Wi-Fi Direct scans")
        }
        rescan.run()
    }

    private fun locationOn(): Boolean = runCatching {
        val lm = context.getSystemService(android.location.LocationManager::class.java)
        if (Build.VERSION.SDK_INT >= 28) lm.isLocationEnabled else true
    }.getOrDefault(true)

    fun connect(address: String) {
        stopScanning()
        val device = seen[address]
        val config = WifiP2pConfig().apply {
            deviceAddress = address
            // 0 = let the car own the group. Then its address is simply the group owner's, which needs no
            // mDNS; with -1 some phones made themselves owner and depended on finding the car by mDNS.
            groupOwnerIntent = 0
            if (device == null || device.wpsPbcSupported()) wps.setup = WpsInfo.PBC
        }
        logger.log("connecting to ${device?.deviceName ?: address}")
        // Many phones (Samsung especially) refuse connect() with BUSY while a peer discovery is still running.
        manager.stopPeerDiscovery(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() = doConnect(config)
            override fun onFailure(reason: Int) = doConnect(config)
        })
    }

    private fun doConnect(config: WifiP2pConfig) {
        if (closed) return
        manager.connect(channel, config, object : WifiP2pManager.ActionListener {
            override fun onSuccess() = logger.log("connect: ok")
            override fun onFailure(reason: Int) {
                logger.log("connect failed: ${reasonName(reason)}")
                if (!closed) listener.onConnectFailed(reason)
            }
        })
    }

    fun disconnect() {
        manager.removeGroup(channel, logged("disconnect"))
    }

    fun close() {
        if (closed) return
        closed = true
        probing = false
        stopScanning()
        stopNsd()
        runCatching { context.unregisterReceiver(receiver) }
        runCatching { channel.close() }
    }

    private fun stopScanning() {
        scanning = false
        main.removeCallbacks(rescan)
    }

    private fun onPeerList(list: WifiP2pDeviceList) {
        val peers = list.deviceList.filter { !it.deviceName.isNullOrBlank() }.map { d ->
            seen[d.deviceAddress] = d
            // Every drive's log shows whether the car's address changes after a restart.
            logger.log("peer: '${d.deviceName}' ${d.deviceAddress} type=${d.primaryDeviceType} status=${d.status}")
            NearbyDevice(d.deviceName, d.deviceAddress, isCarType(d.primaryDeviceType))
        }
        listener.onPeers(peers)
    }

    private fun onConnectionInfo(info: WifiP2pInfo) {
        if (closed) return
        if (info.groupFormed) {
            if (groupFormed) return
            groupFormed = true
            carReported = false
            logger.log("group formed: phoneIsOwner=${info.isGroupOwner} owner=${info.groupOwnerAddress?.hostAddress}")
            val owner = info.groupOwnerAddress?.hostAddress
            if (!info.isGroupOwner && owner != null) {
                listener.onCarReachable(owner, p2pAddress(owner))
            } else {
                findCarByMdns()
                probeSubnet()
            }
        } else if (groupFormed) {
            groupFormed = false
            probing = false
            stopNsd()
            logger.log("group lost")
            listener.onGroupLost()
        }
    }

    /** When the phone owns the group, the car's address only comes from its _EasyConn._tcp record. */
    private fun findCarByMdns() {
        stopNsd()
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) = logger.log("mDNS: looking for $type")
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, code: Int) = logger.log("mDNS: start failed $code")
            override fun onStopDiscoveryFailed(type: String, code: Int) {}
            override fun onServiceLost(s: NsdServiceInfo) {}
            override fun onServiceFound(s: NsdServiceInfo) {
                @Suppress("DEPRECATION")
                nsd.resolveService(s, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(s: NsdServiceInfo, code: Int) = logger.log("mDNS: resolve failed $code")
                    override fun onServiceResolved(s: NsdServiceInfo) {
                        @Suppress("DEPRECATION")
                        val host = s.host?.hostAddress ?: return
                        logger.log("mDNS: '${s.serviceName}' at $host:${s.port}")
                        main.post {
                            if (!carReported && !closed && groupFormed) {
                                carReported = true
                                probing = false
                                listener.onCarReachable(host, p2pAddress(host))
                            }
                        }
                    }
                })
            }
        }
        nsd.discoverServices("_EasyConn._tcp.", NsdManager.PROTOCOL_DNS_SD, l)
        nsdListener = l
    }

    /** The other half of finding the car as group owner; see [CarProbe]. Retries while the group lasts. */
    private fun probeSubnet() {
        if (probing) return
        probing = true
        Thread({
            val deadline = android.os.SystemClock.elapsedRealtime() + PROBE_WINDOW_MS
            while (probing && !closed && groupFormed && android.os.SystemClock.elapsedRealtime() < deadline) {
                val own = p2pAddress()
                if (own == null) {
                    Thread.sleep(500) // DHCP on our own group can lag the "group formed" broadcast
                    continue
                }
                val host = CarProbe.findOpenPort(CarProbe.subnetHosts(own), CarHello.PORT, own) { !probing || closed }
                if (host != null) {
                    logger.log("subnet probe: car answers on $host:${CarHello.PORT}")
                    main.post {
                        if (!carReported && !closed && groupFormed) {
                            carReported = true
                            probing = false
                            stopNsd()
                            listener.onCarReachable(host, own)
                        }
                    }
                    return@Thread
                }
                Thread.sleep(1_000)
            }
            if (probing) logger.log("subnet probe: no car on the group's subnet")
            probing = false
        }, "car-subnet-probe").apply { isDaemon = true }.start()
    }

    private fun stopNsd() {
        nsdListener?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        nsdListener = null
    }

    private fun logged(what: String) = object : WifiP2pManager.ActionListener {
        override fun onSuccess() = logger.log("$what: ok")
        override fun onFailure(reason: Int) = logger.log("$what failed: ${reasonName(reason)}")
    }

    companion object {
        private const val RESCAN_MS = 8_000L
        private const val PROBE_WINDOW_MS = 25_000L

        fun reasonName(reason: Int) = when (reason) {
            WifiP2pManager.ERROR -> "ERROR (0)"
            WifiP2pManager.P2P_UNSUPPORTED -> "P2P_UNSUPPORTED (1)"
            WifiP2pManager.BUSY -> "BUSY (2)"
            WifiP2pManager.NO_SERVICE_REQUESTS -> "NO_SERVICE_REQUESTS (3)"
            else -> "reason $reason"
        }

        /**
         * The phone's own address on the Wi-Fi Direct interface, so the hello leaves through it.
         * With [near] (the car's address), the address on the car's subnet wins even if the interface
         * isn't named p2p*: names differ between phone makers.
         */
        fun p2pAddress(near: String? = null): Inet4Address? = runCatching {
            val all = NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp }
                .flatMap { i -> i.inetAddresses.toList().filterIsInstance<Inet4Address>().map { i.name to it } }
            val car = near?.let { runCatching { InetAddress.getByName(it) }.getOrNull() }
            all.firstOrNull { car != null && CarProbe.sameSubnet(it.second, car) }?.second
                ?: all.firstOrNull { it.first.startsWith("p2p") }?.second
                // Android's own Wi-Fi Direct group subnet, for interfaces named something else.
                ?: all.firstOrNull { it.second.hostAddress?.startsWith("192.168.49.") == true }?.second
        }.getOrNull()
    }
}
