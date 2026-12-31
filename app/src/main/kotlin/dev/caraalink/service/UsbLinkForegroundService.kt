package dev.caraalink.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import dev.caraalink.link.CarSession
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import dev.caraalink.MainActivity
import dev.caraalink.connection.ConnectionPhase
import dev.caraalink.connection.ConnectionSnapshot
import dev.caraalink.connection.ConnectionStateHolder
import dev.caraalink.R
import dev.caraalink.settings.AppSettings
import dev.caraalink.connection.CarLink
import dev.caraalink.connection.LanStep
import dev.caraalink.connection.WirelessPhase
import dev.caraalink.diagnostics.AdbHandshakeProbe
import dev.caraalink.diagnostics.DiagnosticLogger
import dev.caraalink.link.QdTransport
import dev.caraalink.link.SocketTransport
import dev.caraalink.wireless.CarHello
import dev.caraalink.wireless.CarMatch
import dev.caraalink.wireless.HotspotControl
import dev.caraalink.wireless.HotspotFinder
import dev.caraalink.wireless.NearbyDevice
import dev.caraalink.wireless.RememberedCar
import dev.caraalink.wireless.WirelessLink
import dev.caraalink.wireless.findCar
import java.net.InetAddress
import dev.caraalink.diagnostics.UsbSnifferDiagnostic

/**
 * Keeps the USB link alive while the app is backgrounded (screen off is
 * expected and fine — see claude/roadmap.md; this does NOT force the screen
 * on, only holds a partial wake lock so the CPU doesn't doze mid-read).
 * Currently only drives [UsbSnifferDiagnostic]; swap in the real protocol
 * once Phase 3 lands.
 */
class UsbLinkForegroundService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private var sniffer: UsbSnifferDiagnostic? = null
    private var adbProbe: AdbHandshakeProbe? = null
    private var session: CarSession? = null
    private var pendingAccessory: UsbAccessory? = null
    private var resumeActiveMode: ((UsbAccessory) -> Unit)? = null
    private var detachStopRunnable: Runnable? = null
    // Confirmed from real logs (chatgpt-status.md "EIO" findings): the
    // Mirror transport dies with "read failed: EIO" after sustained use,
    // at a different request count every time -- not a fixed timeout or
    // counter, looks like CarbitLink itself dropping the link. Previously
    // this always fell straight to stopSelfCleanly(), which is the actual
    // mechanism behind the long-standing "have to manually toggle head
    // unit server" complaint. The accessory is usually still physically
    // attached when this happens (unlike a real unplug, which the
    // detachReceiver below already handles separately with its own grace
    // period) -- reusing the already-granted [pendingAccessory] avoids
    // re-triggering Android's accessory chooser (see maybeScheduleReconnect's
    // comment for why a *fresh* openAccessory() retry loop was avoided
    // before). Capped and backed off so a permanently-dead link still gives
    // up instead of retrying forever.
    private var transportReconnectAttempts = 0
    private var transportReconnectRunnable: Runnable? = null
    private var stopping = false

    private val wirelessLog by lazy { DiagnosticLogger(this, "wireless") }
    private val phoneLog by lazy { DiagnosticLogger(this, "phone") }
    private var wirelessLink: WirelessLink? = null
    private var wirelessTarget: RememberedCar? = null
    private var connectingTo: String? = null
    private var connectFailures = 0
    private var carHost: Pair<String, InetAddress?>? = null
    private var wirelessStreamed = false
    private var wirelessTimeout: Runnable? = null
    private var reconnectUntil = 0L
    /** Hotspot mode: the head unit joined the phone's hotspot instead of Wi-Fi Direct. */
    private var hotspotFinder: HotspotFinder? = null
    /** Before the first stream, hotspot mode gives up at this elapsedRealtime. */
    private var hotspotDeadline = 0L

    /** The head unit answered on this hotspot connection (its CLIENT_INFO arrived), even if no picture came yet. */
    @Volatile private var wirelessCarSeen = false

    private val stateListener: (ConnectionSnapshot) -> Unit = {
        if (it.link == CarLink.WIRELESS && (it.phase == ConnectionPhase.ATTACHED || it.phase == ConnectionPhase.STREAMING)) {
            wirelessCarSeen = true
        }
        updateNotification(it)
        // A reconnect that streams again refills the budget; a dead link never streams, so it still gives up.
        if (it.phase == ConnectionPhase.STREAMING && it.link == CarLink.WIRELESS && it.wireless != WirelessPhase.IDLE) {
            handler.post { onWirelessStreaming() }
        }
        if (it.phase == ConnectionPhase.STREAMING) {
            handler.post { transportReconnectAttempts = 0 }
            AppSettings.setCarConnectedOnce(this)
            // Once per drive: the Bluetooth audio device connected now is the car's (see CarBluetooth).
            if (!btLearned) {
                btLearned = true
                handler.post {
                    dev.caraalink.wireless.CarBluetooth.clearOffer(this)
                    dev.caraalink.wireless.CarBluetooth.learn(this, phoneLog)
                }
            }
        } else if (it.phase == ConnectionPhase.DISCONNECTED || it.phase == ConnectionPhase.ERROR) {
            btLearned = false
        }
    }

    @Volatile private var btLearned = false
    /** When the car's Bluetooth last dropped: a session ending soon after means the car was switched off. */
    private var carOffAt = 0L
    /** This search was started by the car's Bluetooth connecting (not from the phone). */
    private var searchFromCarBt = false

    /**
     * The car's Bluetooth dropped, which happens the moment the head unit is switched off: stop the radio and
     * music and close YouTube now, rather than when the Wi-Fi link times out some seconds later.
     */
    private fun onCarBluetoothGone() {
        // A search the car's Bluetooth started, still only looking: the car is off again, so stop looking.
        if (searchFromCarBt && isHotspot && !wirelessStreamed && ConnectionStateHolder.snapshot.wireless == WirelessPhase.SEARCHING) {
            wirelessLog.log("car Bluetooth gone before the head unit connected -- stopping the search")
            hotspotOffWithCar()
            endWireless(WirelessPhase.IDLE)
            return
        }
        if (!AppSettings.stopWithCar(this)) return
        carOffAt = android.os.SystemClock.elapsedRealtime()
        phoneLog.log("car Bluetooth gone -- stopping what plays")
        dev.caraalink.link.CarMedia.stopAll(this, phoneLog, "car Bluetooth off")
        // The hotspot follows the car: switching it off cuts the head unit off at once, and the session then
        // ends by itself (disconnecting everything) instead of waiting for the Wi-Fi link to time out.
        if (isHotspot) hotspotOffWithCar()
        val s = session
        if (s != null) {
            s.closeAppsForCarGone()
        } else {
            // No car on the line any more: Android Auto kept for a reconnect would only play on from the phone.
            dev.caraalink.aa.AaSessionProbe.active?.stop()
        }
    }

    // Shouldn't keep running (and showing a notification) indefinitely once
    // actually unplugged from the car -- 30s grace in case it's a brief
    // reseat, then quietly stop: no lingering service, no lingering AA
    // reconnect loop, notification gone.
    private val detachReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            Log.i(TAG, "USB_ACCESSORY_DETACHED -- stopping in 30s unless reattached")
            detachStopRunnable?.let { handler.removeCallbacks(it) }
            val runnable = Runnable {
                Log.i(TAG, "detachStopRunnable: still unplugged after 30s, stopping")
                stopping = true
                stopSelfCleanly()
            }
            detachStopRunnable = runnable
            handler.postDelayed(runnable, 30_000L)
        }
    }

    // Testers report car blackouts on screen lock; this puts the lock next to them in the log.
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) =
            phoneLog.log(intent.action.orEmpty().substringAfterLast('.'))
    }

    // Notifications in the language chosen in Settings.
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(dev.caraalink.settings.Lang.wrap(newBase))

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        registerReceiver(screenReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        })
        ConnectionStateHolder.addListener(stateListener)
        dev.caraalink.wireless.CarBluetooth.onCarGone = { onCarBluetoothGone() }
        val filter = IntentFilter(UsbManager.ACTION_USB_ACCESSORY_DETACHED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(detachReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(detachReceiver, filter)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.i(TAG, "onStartCommand: action=${intent?.action}")
        when (intent?.action) {
            ACTION_START_SNIFFER -> handleStart(intent) { accessory -> beginSniffing(accessory) }
            ACTION_START_ADB_PROBE -> handleStart(intent) { accessory -> beginAdbProbe(accessory) }
            ACTION_START_SESSION -> {
                // A replug while this service still holds a cable is the same drive, not a fresh connection.
                val fresh = pendingAccessory == null
                handleStart(intent) { accessory -> beginSession(accessory, fresh) }
            }
            ACTION_START_WIRELESS -> {
                val address = intent.getStringExtra(EXTRA_CAR_ADDRESS)
                val target = address?.let { RememberedCar(intent.getStringExtra(EXTRA_CAR_NAME) ?: it, it) }
                    ?: AppSettings.wirelessCar(this)
                beginWireless(target)
            }
            ACTION_START_HOTSPOT -> beginHotspot(
                if (intent.getStringExtra(EXTRA_LAN_MODE) == LAN_SAME_WIFI) AppSettings.LanMode.SAME_WIFI
                else if (intent.getStringExtra(EXTRA_LAN_MODE) == LAN_HOTSPOT) AppSettings.LanMode.HOTSPOT
                else AppSettings.lanMode(this),
                fromCarBluetooth = intent.getBooleanExtra(EXTRA_FROM_CAR_BT, false),
                restartHotspot = intent.getBooleanExtra(EXTRA_RESTART_HOTSPOT, false),
            )
            ACTION_WATCH_HOTSPOT -> startWatch()
            ACTION_START_MIRROR -> startMirror(intent)
            ACTION_RECONNECT -> reconnectNow()
            ACTION_CAR_APP -> {
                val app = when (intent.getStringExtra(EXTRA_CAR_APP)) {
                    CAR_APP_YOUTUBE -> dev.caraalink.video.CarDisplay.Mode.YOUTUBE
                    CAR_APP_RADIO -> dev.caraalink.video.CarDisplay.Mode.RADIO
                    else -> null
                }
                val s = session
                if (app != null && s != null) s.openCarApp(app) else phoneLog.log("car app $app: no car connected")
            }
            ACTION_STOP_MIRROR -> session?.stopMirror()
            ACTION_STOP -> {
                Log.i(TAG, "onStartCommand: ACTION_STOP")
                // Stopped by hand from the notification: no waiting for the hotspot either, until the app opens again.
                stopWatch()
                if (wirelessStreamed || wirelessCarSeen) dev.caraalink.link.CarMedia.stopAll(this, phoneLog, "stopped from the notification")
                stopping = true
                stopSelfCleanly()
            }
        }
        return START_NOT_STICKY
    }

    private fun handleStart(intent: Intent, begin: (UsbAccessory) -> Unit) {
        val accessory = intent.getParcelableExtra<UsbAccessory>(UsbManager.EXTRA_ACCESSORY)
        if (accessory == null) {
            Log.w(TAG, "handleStart: ${intent.action} with no EXTRA_ACCESSORY")
            return
        }
        Log.i(TAG, "handleStart: ${intent.action} with accessory=${accessory.manufacturer}/${accessory.model}")
        pendingAccessory = accessory
        // The cable wins: drop any wireless search before the cable session starts.
        closeWireless(disconnect = true)
        detachStopRunnable?.let { handler.removeCallbacks(it) }
        detachStopRunnable = null
        // A fresh connect request from outside (user action, accessory
        // attach) -- not an internal transport-failure retry -- so the
        // backoff/stop state from any earlier reconnect attempt no longer
        // applies.
        transportReconnectRunnable?.let { handler.removeCallbacks(it) }
        transportReconnectRunnable = null
        transportReconnectAttempts = 0
        stopping = false
        // CRASH SEEN ON REAL HARDWARE (claude/roadmap.md): starting a
        // connectedDevice-typed foreground service throws SecurityException
        // once the accessory's permission grant has lapsed (e.g. it was
        // unplugged between the intent being sent and this running). Don't
        // let that take the whole app down.
        val started = try {
            startForegroundWithMic()
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "startForeground(connectedDevice) refused -- accessory permission likely lapsed", e)
            ConnectionStateHolder.update { it.copy(phase = ConnectionPhase.ERROR, lastError = "No USB accessory permission") }
            stopSelf()
            false
        }
        if (started) {
            acquireWakeLock()
            begin(accessory)
        }
    }

    private fun beginSniffing(accessory: UsbAccessory) {
        Log.i(TAG, "beginSniffing: ${accessory.manufacturer}/${accessory.model}")
        adbProbe?.stop()
        sniffer?.stop()
        val s = UsbSnifferDiagnostic(this)
        sniffer = s
        resumeActiveMode = ::beginSniffing
        s.start(accessory)
    }

    private fun beginAdbProbe(accessory: UsbAccessory) {
        Log.i(TAG, "beginAdbProbe: ${accessory.manufacturer}/${accessory.model}")
        sniffer?.stop()
        adbProbe?.stop()
        val p = AdbHandshakeProbe(this)
        adbProbe = p
        resumeActiveMode = ::beginAdbProbe
        p.start(accessory)
    }

    private fun beginSession(accessory: UsbAccessory, fresh: Boolean = false) {
        // Stop a wireless session while link is still WIRELESS, so its ERROR can't stop the service.
        // It keeps Android Auto running, and the cable session attaches to it (openAndroidAuto).
        if (ConnectionStateHolder.snapshot.link == CarLink.WIRELESS) {
            session?.stop()
            session = null
        }
        ConnectionStateHolder.update { it.copy(link = CarLink.CABLE, wireless = WirelessPhase.IDLE, suggestion = null) }
        Log.i(TAG, "beginSession: ${accessory.manufacturer}/${accessory.model}")
        sniffer?.stop()
        adbProbe?.stop()
        session?.stop()
        lateinit var s: CarSession
        s = CarSession(this, accessory, showSupportPage = supportPageDue(fresh)) { reason ->
            handler.post {
                Log.i(TAG, "session ended: $reason")
                // A replaced session's end must not stop the service under the new one.
                if (session !== s) return@post
                session = null
                if (!stopping && isTransportIoFailure(reason) && pendingAccessory != null) {
                    scheduleTransportReconnect()
                } else {
                    stopSelfCleanly()
                }
            }
        }
        session = s
        if (!s.start()) {
            ConnectionStateHolder.update { it.copy(phase = ConnectionPhase.ERROR, lastError = "openAccessory() returned null") }
            session = null
            // openAccessory() can fail this way for a beat right after a
            // physical USB-C reconnect (uevent port0-partner "add" lands a
            // few hundred ms before the accessory is actually openable) --
            // confirmed live: a reconnect attempt landed here mid-retry
            // sequence and this unconditionally called stopSelfCleanly(),
            // throwing away the remaining retry budget even though the
            // accessory physically came back ~4s later. Route through the
            // same retry path as a transport read/write failure instead of
            // giving up on the first miss.
            if (!stopping && pendingAccessory != null) {
                scheduleTransportReconnect()
            } else {
                stopSelfCleanly()
            }
            return
        }
    }

    override fun onDestroy() {
        stopWatch()
        closeWireless(disconnect = true)
        session?.stop()
        session = null
        ConnectionStateHolder.removeListener(stateListener)
        // Nothing runs any more: no notification may stay behind.
        runCatching { getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID) }
        dev.caraalink.wireless.CarBluetooth.onCarGone = null
        detachStopRunnable?.let { handler.removeCallbacks(it) }
        detachStopRunnable = null
        runCatching { unregisterReceiver(detachReceiver) }
        runCatching { unregisterReceiver(screenReceiver) }
        sniffer?.stop()
        adbProbe?.stop()
        releaseWakeLock()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * Called by the sniffer/transport layer (via ConnectionStateHolder) on
     * link loss. No auto-retry here (holding/retrying the accessory blocked
     * Android's app chooser on the next plug-in) -- just release everything;
     * [detachReceiver] handles the real "give it 30s in case it's a brief
     * reseat" grace period off the actual USB detach event instead.
     */
    // An ERROR left by the last service instance isn't news. Treating it as new stopped a replugged cable's session.
    private var lastPhase: ConnectionPhase? = ConnectionStateHolder.snapshot.phase

    private fun maybeScheduleReconnect(snapshot: ConnectionSnapshot) {
        val previous = lastPhase
        lastPhase = snapshot.phase
        // Wireless runs its own reconnect window; see onWirelessSessionEnded.
        if (!shouldStopOnError(previous, snapshot)) return
        // A cable session's end callback reopens or stops; stopping here left its reopen running unprotected.
        if (session != null) return
        stopSelfCleanly()
    }

    /**
     * Android 14 refuses a microphone-typed start from the background (transport reconnects run there),
     * so fall back to connectedDevice alone rather than failing the session.
     */
    private fun startForegroundWithMic(wireless: Boolean = false) {
        val notification = buildNotification(ConnectionStateHolder.snapshot)
        val micGranted = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
        // Wi-Fi Direct scans count as location access up to Android 12, so a reconnect mid-drive needs this type.
        val location = if (wireless && needsLocationForWifiDirect() && hasFineLocation()) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
        // The microphone type only exists from Android 11; on 10 it's an undeclared type and throws.
        if (micGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or location
                startForeground(NOTIFICATION_ID, notification, types)
                fgTypes = types
                phoneLog.log("service started with microphone")
                return
            } catch (e: SecurityException) {
                Log.w(TAG, "startForeground with microphone refused -- retrying connectedDevice only", e)
            }
        }
        phoneLog.log("service started without microphone (permission=$micGranted)")
        try {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or location)
            fgTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or location
        } catch (e: SecurityException) {
            // Started from the background (hotspot came on, car Bluetooth): location isn't allowed there either.
            Log.w(TAG, "startForeground with location refused -- connectedDevice only", e)
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            fgTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        }
    }

    /** The foreground types the service runs with now (0 = not in the foreground). */
    private var fgTypes = 0

    /**
     * The owner agreed to share the phone screen (MirrorConsentActivity). Android 14 wants the service to be
     * running as a mediaProjection-typed foreground service before getMediaProjection is called.
     */
    private fun startMirror(intent: Intent) {
        val s = session
        @Suppress("DEPRECATION")
        val data = intent.getParcelableExtra<Intent>(EXTRA_MIRROR_DATA)
        val code = intent.getIntExtra(EXTRA_MIRROR_CODE, 0)
        if (s == null || data == null) {
            phoneLog.log("mirror: no car connected (session=${s != null}), nothing to show it on")
            return
        }
        val notification = buildNotification(ConnectionStateHolder.snapshot)
        val base = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        val micGranted = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val withMic = if (micGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) base or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else base
        val started = runCatching { startForeground(NOTIFICATION_ID, notification, withMic); withMic }
            .recoverCatching { startForeground(NOTIFICATION_ID, notification, base); base }
        started.getOrNull()?.let { fgTypes = it }
        if (started.isFailure) {
            phoneLog.log("mirror: foreground start refused: ${started.exceptionOrNull()}")
            return
        }
        val projection = runCatching {
            getSystemService(android.media.projection.MediaProjectionManager::class.java).getMediaProjection(code, data)
        }.onFailure { phoneLog.log("mirror: getMediaProjection failed: $it") }.getOrNull() ?: return
        phoneLog.log("mirror: starting")
        s.startMirror(projection)
    }

    private fun needsLocationForWifiDirect() = Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2

    private fun hasFineLocation() =
        checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED

    // --- wireless ---

    private fun beginWireless(target: RememberedCar?) {
        // startForegroundService needs startForeground even when there turns out to be nothing to do.
        startForegroundWithMic(wireless = true)
        if (target == null || ConnectionStateHolder.snapshot.link == CarLink.CABLE) {
            wirelessLog.log("start wireless ignored: ${if (target == null) "no car" else "cable session active"}")
            if (session == null) stopSelfCleanly()
            return
        }
        wirelessLog.log("start wireless: looking for '${target.name}' ${target.address}")
        stopping = false
        acquireWakeLock()
        closeWireless(disconnect = false)
        acquireWifiLock()
        wirelessTarget = target
        wirelessStreamed = false
        searchFromCarBt = false
        connectFailures = 0
        ConnectionStateHolder.update {
            it.copy(link = CarLink.WIRELESS, wireless = WirelessPhase.SEARCHING, suggestion = null,
                phase = ConnectionPhase.DISCONNECTED, target = target)
        }
        startWirelessSession(fresh = true)
        wirelessLink = WirelessLink(this, wirelessLog, wirelessListener).also { it.scan() }
        armWirelessTimeout(SEARCH_TIMEOUT_MS) { endWireless(WirelessPhase.NOT_FOUND) }
    }

    /**
     * Wireless for cars whose head unit connects to the phone's hotspot (CarbitLink "Android WiFi").
     * Same protocol and session as Wi-Fi Direct; only finding the car differs (see HotspotFinder).
     */
    private fun beginHotspot(
        mode: AppSettings.LanMode,
        fromCarBluetooth: Boolean = false,
        restartHotspot: Boolean = false,
        fromWatch: Boolean = false,
    ) {
        // From the hotspot coming on too: try for the microphone (voice search on the car), Android may say no.
        startForegroundWithMic(wireless = true)
        // Once the hotspot way is in use, the end of a drive goes back to waiting instead of stopping.
        if (mode == AppSettings.LanMode.HOTSPOT && AppSettings.autoHotspotWatch(this)) enableWatch()
        if (ConnectionStateHolder.snapshot.link == CarLink.CABLE) {
            wirelessLog.log("start hotspot ignored: cable session active")
            return
        }
        // Always fresh: Connect tapped while something is still running (a search, a half-open link, an old
        // session) throws all of it away first, so nothing stale from before stands between the phone and the
        // head unit -- new listeners, new search, new session.
        if (isHotspot || session != null || hotspotFinder != null) {
            wirelessLog.log("connect tapped -- dropping the old search/session and starting fresh")
            transportReconnectRunnable?.let { handler.removeCallbacks(it) }
            transportReconnectRunnable = null
            val old = session
            session = null
            old?.stop()
        }
        // A fresh Connect starts on the car Home, not in a video from an earlier connection.
        dev.caraalink.video.CarYouTubeResume.clear()
        diag = if (mode == AppSettings.LanMode.HOTSPOT) dev.caraalink.wireless.HotspotDiagnosis { android.os.SystemClock.elapsedRealtime() } else null
        lastVerdict = null
        val official = runCatching { packageManager.getPackageInfo(CarHello.CARBITLINK_PACKAGE, 0); true }.getOrDefault(false)
        if (official) wirelessLog.log("note: CarbitLink-EasyConnection is installed on this phone -- if it runs, it can hold the head unit")
        ConnectionStateHolder.update { it.copy(lanVerdict = null, officialAppInstalled = official) }
        wirelessLog.log("start $mode: waiting for the head unit")
        stopping = false
        acquireWakeLock()
        closeWireless(disconnect = true)
        lanMode = mode
        AppSettings.setLanMode(this, mode)
        acquireWifiLock()
        val name = if (mode == AppSettings.LanMode.SAME_WIFI) R.string.same_wifi_car_name else R.string.hotspot_car_name
        val target = RememberedCar(getString(name), HOTSPOT_ADDRESS)
        wirelessTarget = target
        wirelessStreamed = false
        wirelessCarSeen = false
        carIgnoredHello = null
        searchFromCarBt = fromCarBluetooth
        ConnectionStateHolder.update {
            it.copy(link = CarLink.WIRELESS, wireless = WirelessPhase.SEARCHING, suggestion = null,
                phase = ConnectionPhase.DISCONNECTED, target = target)
        }
        // Hotspot off and the app may switch it: turn it on now (the head unit joins it by itself).
        hotspotKicks = 0
        hotspotUpSince = 0L
        deviceSeenSince = 0L
        if (!fromWatch && mode == AppSettings.LanMode.HOTSPOT && AppSettings.hotspotFollowsCar(this) && HotspotControl.canControl(this) &&
            !hotspotIsOn()
        ) {
            wirelessLog.log("hotspot is off -- turning it on")
            HotspotControl.start(this) { ok, detail ->
                wirelessLog.log("hotspot on: ${if (ok) "ok" else "failed"} ($detail)")
                if (!ok) onHotspotControlFailed(detail)
            }
        } else if (!fromWatch && restartHotspot && mode == AppSettings.LanMode.HOTSPOT && AppSettings.hotspotFollowsCar(this) &&
            HotspotControl.canControl(this) && hotspotIsOn()
        ) {
            // Connect tapped with the hotspot already on: switch it off and on right away, which is what made
            // the head unit connect when done by hand -- it joins afresh and its phone-link app wakes up.
            hotspotKicks = 1
            kickPending = true
            wirelessLog.log("connect tapped -- restarting the hotspot so the head unit joins afresh")
            HotspotControl.restart(this) { ok, detail ->
                kickPending = false
                hotspotUpSince = 0L
                deviceSeenSince = 0L
                wirelessLog.log("hotspot restart: ${if (ok) "ok" else "failed"} ($detail)")
                if (!ok) onHotspotControlFailed(detail)
            }
        }
        // A head unit that connects by itself as soon as it joins the hotspot is let in straight away.
        SocketTransport.lanOpen = true
        SocketTransport.onLanCar = { remote, local -> handler.post { onLanCarConnected(remote, local) } }
        startWirelessSession(fresh = true)
        startHotspotFinder()
        lanMissing = 0
        lanSeen = false
        handler.removeCallbacks(lanWatch)
        handler.postDelayed(lanWatch, 60_000)
        handler.removeCallbacks(lanStepPoll)
        handler.post(lanStepPoll)
        // Bounded either way, so opening the app at home doesn't search all day: longer with auto-reconnect.
        // Started by the car's Bluetooth: the driver is in the car, so wait longer for the hotspot to come on.
        // Started by the hotspot coming on: keep waiting for as long as it stays on (lanWatch ends it when it goes).
        val searchMs = if (fromWatch) LAN_RECONNECT_MAX_MS else if (fromCarBluetooth) CAR_BT_SEARCH_MS
            else if (AppSettings.autoReconnect(this)) LAN_SEARCH_MS else HOTSPOT_SEARCH_MS
        hotspotDeadline = android.os.SystemClock.elapsedRealtime() + searchMs
        armWirelessTimeout(searchMs) { endWireless(WirelessPhase.NOT_FOUND) }
    }

    private fun startHotspotFinder() {
        hotspotFinder?.stop()
        val sameWifi = lanMode == AppSettings.LanMode.SAME_WIFI
        hotspotFinder = HotspotFinder(this, wirelessLog, sameWifi, AppSettings.lastHeadUnitHost(this, lanMode), onDeviceSeen = { host ->
            lanDevice = host
            if (carHost == null && isHotspot) ConnectionStateHolder.update { it.copy(lanStep = LanStep.DEVICE_ON_NETWORK, lanHost = host) }
            handler.post { diag?.device(host); diagnose() }
        }) { host, local, port ->
            if (wirelessTarget?.address != HOTSPOT_ADDRESS) return@HotspotFinder
            carHelloPort = port
            SocketTransport.hotspotPeer = host
            SocketTransport.hotspotLocal = local?.hostAddress
            wirelessListener.onCarReachable(host, local)
        }.also { it.start() }
    }

    /**
     * The head unit connected to us on its own (it does that right after joining the hotspot): no hello
     * needed; stop looking and wait for its session to start.
     */
    private fun onLanCarConnected(remote: String, local: String?) {
        if (stopping || !isHotspot) return
        if (carHost?.first == remote) return
        wirelessLog.log("head unit $remote came by itself -- no search needed")
        carIgnoredHello = null
        diag?.connected()
        diagnose()
        hotspotFinder?.stop()
        hotspotFinder = null
        carHost = remote to runCatching { local?.let { InetAddress.getByName(it) } }.getOrNull()
        ConnectionStateHolder.update { it.copy(lanStep = LanStep.CAR_FOUND, lanHost = remote) }
        val phase = ConnectionStateHolder.snapshot.wireless
        if (phase == WirelessPhase.SEARCHING) {
            ConnectionStateHolder.update { it.copy(wireless = WirelessPhase.CONNECTING) }
            armWirelessTimeout(CONNECT_TIMEOUT_MS) { onAttemptFailed() }
        }
    }

    private val isHotspot get() = wirelessTarget?.address == HOTSPOT_ADDRESS
    private var lanMode = AppSettings.LanMode.HOTSPOT

    /**
     * Keeps the phone's Wi-Fi out of power-save while streaming: with power-save on, Wi-Fi naps between
     * beacons and video arrives in bursts or the car times out. Low-latency mode (Android 10+) applies
     * while the app is in front; the high-performance lock covers the rest where the phone honours it.
     */
    private var wifiLocks: List<android.net.wifi.WifiManager.WifiLock> = emptyList()

    private fun acquireWifiLock() {
        if (wifiLocks.isNotEmpty()) return
        val wm = applicationContext.getSystemService(android.net.wifi.WifiManager::class.java) ?: return
        @Suppress("DEPRECATION")
        wifiLocks = listOf(android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY, android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF)
            .mapNotNull { mode -> runCatching { wm.createWifiLock(mode, "caraalink:wireless-$mode").apply { setReferenceCounted(false); acquire() } }.getOrNull() }
    }

    private fun releaseWifiLock() {
        wifiLocks.forEach { runCatching { if (it.isHeld) it.release() } }
        wifiLocks = emptyList()
    }

    private fun startWirelessSession(fresh: Boolean = false) {
        session?.stop()
        session = null
        lateinit var s: CarSession
        s = CarSession(this, null, keepAndroidAuto = true, showSupportPage = supportPageDue(fresh), stopMediaOnEnd = false) { reason ->
            handler.post { if (session === s) onWirelessSessionEnded(reason) }
        }
        session = s
        s.startWireless()
    }

    private val wirelessListener = object : WirelessLink.Listener {
        override fun onPeers(peers: List<NearbyDevice>) {
            val target = wirelessTarget ?: return
            if (connectingTo != null || carHost != null) return
            when (val match = findCar(peers, target)) {
                is CarMatch.Found -> {
                    connectingTo = match.device.address
                    val found = target.copy(name = match.device.name)
                    wirelessTarget = found
                    val reconnecting = reconnectUntil > 0
                    ConnectionStateHolder.update {
                        it.copy(wireless = if (reconnecting) WirelessPhase.RECONNECTING else WirelessPhase.CONNECTING, suggestion = null, target = found)
                    }
                    wirelessLink?.connect(match.device.address)
                    if (!reconnecting) armWirelessTimeout(CONNECT_TIMEOUT_MS) { onAttemptFailed() }
                }
                is CarMatch.SameName -> ConnectionStateHolder.update { it.copy(suggestion = match.device) }
                CarMatch.None -> {}
            }
        }

        override fun onCarReachable(host: String, local: InetAddress?) {
            carHost = host to local
            diag?.port("$host:$carHelloPort")
            local?.hostAddress?.let { diag?.ourAddress = it }
            diagnose()
            if (isHotspot) ConnectionStateHolder.update { it.copy(lanStep = LanStep.CAR_FOUND, lanHost = host) }
            if (ConnectionStateHolder.snapshot.wireless == WirelessPhase.SEARCHING) {
                ConnectionStateHolder.update { it.copy(wireless = WirelessPhase.CONNECTING) }
                armWirelessTimeout(CONNECT_TIMEOUT_MS) { onAttemptFailed() }
            }
            sendHello(host, local)
        }

        override fun onGroupLost() {
            carHost = null
            connectingTo = null
            if (stopping || wirelessTarget == null) return
            if (!wirelessStreamed) {
                wirelessLink?.scan()
                return
            }
            if (needsLocationForWifiDirect() && !hasFineLocation()) {
                notifyOpenToReconnect()
                endWireless(WirelessPhase.IDLE)
                return
            }
            wirelessLog.log("link lost -- reconnecting for up to ${RECONNECT_WINDOW_MS / 1000}s")
            reconnectUntil = android.os.SystemClock.elapsedRealtime() + RECONNECT_WINDOW_MS
            ConnectionStateHolder.update { it.copy(wireless = WirelessPhase.RECONNECTING) }
            startWirelessSession()
            wirelessLink?.scan()
            armWirelessTimeout(RECONNECT_WINDOW_MS) { endWireless(WirelessPhase.IDLE) }
        }

        override fun onWifiOff() = endWireless(WirelessPhase.WIFI_OFF)

        /** A refused connect() used to sit until the 30 s timeout; scan again and retry a few times instead. */
        override fun onConnectFailed(reason: Int) {
            if (stopping || wirelessTarget == null || carHost != null) return
            if (++connectFailures > MAX_CONNECT_FAILURES) {
                wirelessLog.log("connect refused $connectFailures times -- leaving it to the attempt timeout")
                return
            }
            wirelessLog.log("connect refused (${WirelessLink.reasonName(reason)}), retry $connectFailures/$MAX_CONNECT_FAILURES in 2 s")
            handler.postDelayed({
                if (stopping || wirelessTarget == null || carHost != null) return@postDelayed
                connectingTo = null
                wirelessLink?.scan()
            }, 2_000)
        }
    }

    /** Our own name first; CarbitLink's only if the car hasn't connected back within 3 s. */
    private fun sendHello(host: String, local: InetAddress?) {
        Thread({
            val before = SocketTransport.accepted
            val wanted = { !stopping && carHost?.first == host }

            // First ask the head unit itself (unicast mDNS): it answers only while its EasyConnection screen is
            // looking for a phone, and its record names the hello port and the package it expects.
            var record = dev.caraalink.wireless.MdnsProbe.query(host)
            if (record == null) {
                wirelessLog.log("mDNS: head unit $host doesn't answer -- its EasyConnection screen isn't looking for a phone")
                handler.post { diag?.mdns(answered = false); diagnose() }
                // One hello anyway (some head units have no mDNS), then watch for the screen to be opened: the
                // moment it answers, the full hello goes out -- no need to tap Connect again.
                if (helloOnce(host, local, carHelloPort, "carbitlink", CarHello.CARBITLINK_PACKAGE, before)) return@Thread
                val until = android.os.SystemClock.elapsedRealtime() + MDNS_WATCH_MS
                while (record == null && wanted() && android.os.SystemClock.elapsedRealtime() < until) {
                    Thread.sleep(1_500)
                    if (SocketTransport.accepted > before) {
                        wirelessLog.log("head unit connected by itself")
                        return@Thread
                    }
                    record = dev.caraalink.wireless.MdnsProbe.query(host, timeoutMs = 700, tries = 1)
                }
                if (record == null) {
                    if (wanted()) handler.post { if (carHost?.first == host) onAttemptFailed() }
                    return@Thread
                }
                wirelessLog.log("mDNS: head unit woke up (EasyConnection screen opened)")
            }
            val rec = record ?: return@Thread
            wirelessLog.log("mDNS record from head unit: ${rec.describe()}")
            handler.post { diag?.mdns(answered = true, busy = rec.busy); diagnose() }
            if (rec.busy) wirelessLog.log("head unit reports it is already connected by another channel")

            // Its record's port and package first; then the other known hello ports (if open) and packages.
            val first = rec.port?.takeIf { it in 1..65535 } ?: carHelloPort
            val others = (listOf(carHelloPort) + CarHello.HELLO_PORTS).distinct().filter { it != first }
                .filter { dev.caraalink.wireless.CarProbe.openPorts(host, listOf(it), local, 600).isNotEmpty() }
            val ports = listOf(first) + others
            val hellos = (listOfNotNull(rec.packageName?.let { "head unit's" to it }) +
                listOf("carbitlink" to CarHello.CARBITLINK_PACKAGE, "own" to packageName)
                    .sortedBy { (label, _) -> if (label == AppSettings.helloFirst(this)) 0 else 1 })
                .distinctBy { it.second }
            for (port in ports) for ((label, pkg) in hellos) {
                if (!wanted()) return@Thread
                if (helloOnce(host, local, port, label, pkg, before)) return@Thread
            }
            handler.post { if (carHost?.first == host) onAttemptFailed() }
        }, "car-hello").start()
    }

    /** One hello and the wait for the connect-back; true (and remembered) when the head unit connected. */
    private fun helloOnce(host: String, local: InetAddress?, port: Int, label: String, pkg: String, before: Int): Boolean {
        // Looked up again each time: right after the group forms our own address may not be assigned yet.
        val bind = WirelessLink.p2pAddress(host) ?: local
        wirelessLog.log("hello as $label ($pkg) to $host:$port from ${bind?.hostAddress ?: "any interface"}")
        // Reconnecting: a few quick tries, then the finder takes over and tries again as soon as the
        // head unit answers on its hello port, instead of sitting ~40 s on one dead attempt.
        val answered = CarHello.send(host, bind, pkg, port = port, attempts = if (reconnectUntil > 0L) 3 else 10)
        val until = android.os.SystemClock.elapsedRealtime() + HELLO_WAIT_MS
        while (SocketTransport.accepted == before && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(100)
        val connectBack = SocketTransport.accepted > before
        handler.post { diag?.hello(answered, connectBack); diagnose() }
        if (connectBack) {
            wirelessLog.log("hello answered: $label on port $port (reply=$answered)")
            handler.post { carHelloPort = port }
            if (label != "head unit's") AppSettings.setHelloFirst(this, label)
            return true
        }
        wirelessLog.log("hello as $label on port $port: no connect-back (reply=$answered)")
        return false
    }

    /** Gives up, or inside the reconnect window drops the attempt and scans again. */
    private fun onAttemptFailed() {
        if (isHotspot) {
            // Keep looking until the search or reconnect timeout (armed when it started) runs out.
            val now = android.os.SystemClock.elapsedRealtime()
            // Its link port answered, yet no connect-back: the head unit's phone-link screen is closed. Tell the
            // owner exactly that (open EasyConnection on the head unit) while the hellos keep going.
            carHost?.first?.let { ignored ->
                if (!wirelessStreamed) {
                    carIgnoredHello = ignored
                    ConnectionStateHolder.update { it.copy(lanStep = LanStep.CAR_NOT_READY, lanHost = ignored) }
                }
            }
            carHost = null
            if (wirelessStreamed) {
                if (reconnectUntil == 0L) armLanReconnect()
            } else {
                // Found but never connected back: keep trying only until the overall search time is up.
                val left = hotspotDeadline - now
                if (left <= 0) {
                    endWireless(WirelessPhase.NOT_FOUND)
                    return
                }
                ConnectionStateHolder.update { it.copy(wireless = WirelessPhase.SEARCHING) }
                armWirelessTimeout(left) { endWireless(WirelessPhase.NOT_FOUND) }
            }
            wirelessLog.log("hotspot attempt failed -- looking for the head unit again")
            startHotspotFinder()
            return
        }
        val phase = afterFailedAttempt(reconnectUntil, android.os.SystemClock.elapsedRealtime())
        if (phase != null) {
            endWireless(phase)
            return
        }
        wirelessLog.log("attempt failed -- scanning again inside the reconnect window")
        connectingTo = null
        carHost = null
        wirelessLink?.disconnect()
        wirelessLink?.scan()
    }

    private fun onWirelessStreaming() {
        val target = wirelessTarget ?: return
        cancelWirelessTimeout()
        reconnectUntil = 0L
        connectFailures = 0
        wirelessStreamed = true
        diag?.let { wirelessLog.log("DIAGNOSIS: connected | ${it.summary()}") }
        diag = null
        lastVerdict = null
        ConnectionStateHolder.update { it.copy(lanVerdict = null) }
        // Back after a drop (the call ended): the presence check stops.
        wirelessStreamedAgain = true
        presenceHost = null
        handler.removeCallbacks(presenceWatch)
        // A hotspot "car" has no Wi-Fi Direct address; remembering it would break the Wi-Fi Direct reconnect.
        if (!isHotspot) AppSettings.setWirelessCar(this, target)
        if (isHotspot) {
            carHost?.first?.let { AppSettings.setLastHeadUnitHost(this, lanMode, it) }
            AppSettings.setLanLastUsed(this, true)
        }
        ConnectionStateHolder.update { it.copy(wireless = WirelessPhase.IDLE, suggestion = null) }
        wirelessLog.log("streaming to '${target.name}' -- remembered")
    }

    /** The car closed its connections; a group that is still up gets a fresh session and one more hello. */
    private fun onWirelessSessionEnded(reason: String) {
        session = null
        if (stopping || (wirelessLink == null && !isHotspot)) return
        wirelessLog.log("wireless session ended: $reason")
        // Hotspot/same Wi-Fi after the car was showing MFLink: the head unit went off or dropped the link. Stop
        // everything (radio, music, YouTube, Android Auto) and MFLink itself -- nothing waits or reconnects in
        // the background. The next drive starts fresh from the app's Connect button.
        // Also when it had only just answered (no picture yet): a link that breaks is not retried in the background.
        if (isHotspot && (wirelessStreamed || wirelessCarSeen)) {
            if (!wirelessStreamed) {
                diag?.dropped()
                diagnose()
            }
            val host = carHost?.first ?: SocketTransport.hotspotPeer
            val gone = reason.startsWith("head unit gone") || reason.startsWith("phone's Wi-Fi") ||
                android.os.SystemClock.elapsedRealtime() - carOffAt < CAR_OFF_GRACE_MS
            if (host == null || gone) {
                stopForGood("head unit disconnected")
                return
            }
            // The link dropped but the head unit may still be on the hotspot -- a phone call or another screen on
            // it. Then stay ready and connect again as soon as it comes back; only a head unit that has left the
            // hotspot (switched off) ends everything.
            wirelessLog.log("link dropped ($reason) -- is the head unit still on the hotspot?")
            Thread({
                val present = headUnitPresent(host)
                handler.post {
                    if (stopping) return@post
                    if (present) waitForHeadUnit(host) else stopForGood("head unit left the hotspot")
                }
            }, "car-present").start()
            return
        }
        val gone = reason.startsWith("head unit gone") || reason.startsWith("phone's Wi-Fi")
        // The car was switched off (its Bluetooth went just before, or it is gone and its Bluetooth is off):
        // disconnect everything instead of waiting on a car that isn't coming back this drive. The next
        // drive starts by itself when the car's Bluetooth connects.
        val btOff = android.os.SystemClock.elapsedRealtime() - carOffAt < CAR_OFF_GRACE_MS ||
            (gone && dev.caraalink.wireless.CarBluetooth.carConnected == false)
        if (isHotspot && wirelessStreamed && btOff && AppSettings.stopWithCar(this)) {
            wirelessLog.log("car switched off -- disconnecting everything")
            dev.caraalink.aa.AaSessionProbe.active?.stop()
            hotspotOffWithCar()
            endWireless(WirelessPhase.IDLE)
            return
        }
        // Nothing to show Android Auto on any more: close it, so nothing of it plays on from the phone.
        if (gone && AppSettings.stopWithCar(this)) dev.caraalink.aa.AaSessionProbe.active?.stop()
        // Hotspot/same Wi-Fi after a drive was going: reconnect on our own, no Wi-Fi toggling on the car.
        if (isHotspot && wirelessStreamed && reconnectUntil == 0L) armLanReconnect(short = gone)
        val host = carHost
        startWirelessSession()
        if (host == null) {
            if (isHotspot) startHotspotFinder()
            return
        }
        sendHello(host.first, host.second)
    }

    /**
     * After a drop on hotspot/same Wi-Fi: with auto-reconnect on, keep trying for as long as the phone's
     * hotspot (or Wi-Fi) is there, up to a few hours; [lanWatch] ends it once that network is gone.
     */
    // ---- The head unit stepped away (phone call, another screen) but is still on the hotspot -------------------

    /** Set when a picture comes again after a drop; the presence check then has nothing left to do. */
    private var wirelessStreamedAgain = false
    private var presenceHost: String? = null
    private var presenceMisses = 0

    /** Still on the hotspot: its link port answers, or it answers a ping. Network: call off the main thread. */
    private fun headUnitPresent(host: String): Boolean =
        dev.caraalink.wireless.CarProbe.openPorts(host, CarHello.HELLO_PORTS, null, 1_500).isNotEmpty() ||
            runCatching { InetAddress.getByName(host).isReachable(1_500) }.getOrDefault(false)

    /** Everything off for this drive: radio/music/YouTube, Android Auto, and MFLink itself. */
    private fun stopForGood(why: String) {
        wirelessLog.log("$why -- stopping everything (connect again from the app)")
        handler.removeCallbacks(presenceWatch)
        presenceHost = null
        // The drive is over: the next one starts on the car Home, not in last drive's video.
        dev.caraalink.video.CarYouTubeResume.clear()
        dev.caraalink.link.CarMedia.stopAll(this, phoneLog, why)
        dev.caraalink.aa.AaSessionProbe.active?.stop()
        // A deliberate stop, not a "connection problem": the phone's Home shows plain Connect again.
        ConnectionStateHolder.update { it.copy(phase = ConnectionPhase.DISCONNECTED, lastError = null) }
        endWireless(WirelessPhase.IDLE)
    }

    /**
     * Stay ready while the head unit is still on the hotspot: say hello again and again (the head unit connects
     * back once its phone-link screen is up again, e.g. after the call), and check every 10 s that it is still
     * there. Gone twice in a row, or an hour without coming back, ends everything.
     */
    private fun waitForHeadUnit(host: String) {
        wirelessLog.log("head unit $host is still on the hotspot -- staying ready, connecting again when it comes back")
        wirelessStreamedAgain = false
        presenceHost = host
        presenceMisses = 0
        reconnectUntil = android.os.SystemClock.elapsedRealtime() + PRESENT_WAIT_MAX_MS
        ConnectionStateHolder.update { it.copy(wireless = WirelessPhase.RECONNECTING, phase = ConnectionPhase.DISCONNECTED, lastError = null) }
        armWirelessTimeout(PRESENT_WAIT_MAX_MS) { stopForGood("head unit didn't come back within an hour") }
        handler.removeCallbacks(presenceWatch)
        handler.postDelayed(presenceWatch, PRESENCE_CHECK_MS)
        val local = carHost?.second
        startWirelessSession()
        carHost = host to local
        sendHello(host, local)
    }

    private val presenceWatch = object : Runnable {
        override fun run() {
            val host = presenceHost ?: return
            if (stopping || wirelessStreamedAgain) return
            Thread({
                val present = headUnitPresent(host)
                handler.post {
                    if (stopping || wirelessStreamedAgain || presenceHost != host) return@post
                    presenceMisses = if (present) 0 else presenceMisses + 1
                    if (presenceMisses >= 2) {
                        stopForGood("head unit left the hotspot")
                        return@post
                    }
                    handler.postDelayed(this, PRESENCE_CHECK_MS)
                }
            }, "car-present").start()
        }
    }

    private fun armLanReconnect(short: Boolean = false) {
        // A new look for the head unit: the hotspot may be restarted again if it sits there without answering.
        hotspotKicks = 0
        hotspotUpSince = 0L
        deviceSeenSince = 0L
        // The head unit vanished (switched off?): look for it a while, not for hours.
        val window = if (short) CAR_GONE_RECONNECT_MS
            else if (AppSettings.autoReconnect(this)) LAN_RECONNECT_MAX_MS else RECONNECT_WINDOW_MS
        reconnectUntil = android.os.SystemClock.elapsedRealtime() + window
        wirelessLog.log("reconnecting to the head unit (for up to ${window / 60_000} min while the network is up)")
        ConnectionStateHolder.update { it.copy(wireless = WirelessPhase.RECONNECTING) }
        armWirelessTimeout(window) { endWireless(WirelessPhase.IDLE) }
    }

    private var lanMissing = 0
    /** A device seen on the hotspot that isn't answering as a head unit yet (for the checklist). */
    private var lanDevice: String? = null
    /** Where the head unit takes the hello: its mDNS record's port, or whichever of 10930/10931 answered. */
    private var carHelloPort = CarHello.PORT
    /** The head unit's link port answered but it ignored the hello (its phone-link screen is closed). */
    private var carIgnoredHello: String? = null

    /** What this hotspot search has seen, for the plain-words "why not connected yet" (log + phone Home). */
    private var diag: dev.caraalink.wireless.HotspotDiagnosis? = null
    private var lastVerdict: dev.caraalink.wireless.HotspotVerdict? = null

    /** Re-reads the verdict; a change goes to the log as a DIAGNOSIS line and to the phone's Home. */
    private fun diagnose() {
        val d = diag ?: return
        val v = d.verdict()
        if (v == lastVerdict) return
        lastVerdict = v
        val toggle = when (v.toggleWifi) {
            dev.caraalink.wireless.HotspotVerdict.Toggle.NO -> "not needed"
            dev.caraalink.wireless.HotspotVerdict.Toggle.TRY_FIRST -> "only if opening EasyConnection doesn't help"
            dev.caraalink.wireless.HotspotVerdict.Toggle.YES -> "YES"
        }
        wirelessLog.log("DIAGNOSIS: ${v.log} | switch head unit Wi-Fi off/on: $toggle | ${d.summary()}")
        ConnectionStateHolder.update { it.copy(lanVerdict = v) }
    }
    /** The hotspot/Wi-Fi was up at some point of this search (so it going away means the drive is over). */
    private var lanSeen = false

    /** Every 2 s while looking: is the hotspot up yet? For the phone's checklist. */
    private val lanStepPoll = object : Runnable {
        override fun run() {
            if (stopping || !isHotspot || wirelessTarget == null) return
            val up = HotspotFinder.networkUp(this@UsbLinkForegroundService, lanMode == AppSettings.LanMode.SAME_WIFI)
            if (up) lanSeen = true
            diag?.let { d ->
                d.hotspotOn = up
                SocketTransport.hotspotLocal?.let { d.ourAddress = it }
                diagnose()
            }
            maybeKickHotspot(up)
            if (carHost == null) {
                if (!up) lanDevice = null
                val step = when {
                    !up -> LanStep.NO_NETWORK
                    carIgnoredHello != null -> LanStep.CAR_NOT_READY
                    lanDevice != null -> LanStep.DEVICE_ON_NETWORK
                    else -> LanStep.WAITING_FOR_CAR
                }
                val shown = if (step == LanStep.CAR_NOT_READY) carIgnoredHello else lanDevice
                if (ConnectionStateHolder.snapshot.lanStep != step) ConnectionStateHolder.update { it.copy(lanStep = step, lanHost = shown) }
            }
            handler.postDelayed(this, 2_000)
        }
    }

    /** Hotspot up since (0: not up), and since when a device has sat on it without answering. */
    private var hotspotUpSince = 0L
    private var deviceSeenSince = 0L
    private var hotspotKicks = 0
    private var kickPending = false

    /**
     * The head unit is on the hotspot but its phone-link app isn't answering (it only starts looking when its
     * Wi-Fi connects), or nothing has turned up for a long while: restart the hotspot, so the head unit's
     * Wi-Fi connects again -- what switching the head unit's Wi-Fi off and on did by hand. Twice at most per
     * search, and never while a session is running.
     */
    private fun maybeKickHotspot(up: Boolean) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (!up) {
            hotspotUpSince = 0L
            deviceSeenSince = 0L
            return
        }
        if (hotspotUpSince == 0L) hotspotUpSince = now
        if (lanDevice != null && deviceSeenSince == 0L) deviceSeenSince = now
        if (lanDevice == null) deviceSeenSince = 0L
        if (kickPending || hotspotKicks >= MAX_HOTSPOT_KICKS || lanMode != AppSettings.LanMode.HOTSPOT) return
        if (!AppSettings.hotspotFollowsCar(this) || !HotspotControl.canControl(this)) return
        val phase = ConnectionStateHolder.snapshot.wireless
        if (phase != WirelessPhase.SEARCHING && phase != WirelessPhase.RECONNECTING) return
        if (ConnectionStateHolder.snapshot.phase == ConnectionPhase.STREAMING) return
        val silentDevice = deviceSeenSince != 0L && now - deviceSeenSince > KICK_SILENT_DEVICE_MS
        val nothing = now - hotspotUpSince > KICK_NOTHING_MS
        if (!silentDevice && !nothing) return
        hotspotKicks++
        kickPending = true
        wirelessLog.log("head unit ${if (silentDevice) "on the hotspot but not answering" else "not on the hotspot"} -- restarting the hotspot ($hotspotKicks/$MAX_HOTSPOT_KICKS)")
        lanDevice = null
        HotspotControl.restart(this) { ok, detail ->
            kickPending = false
            hotspotUpSince = 0L
            deviceSeenSince = 0L
            wirelessLog.log("hotspot restart: ${if (ok) "ok" else "failed"} ($detail)")
            if (!ok) hotspotKicks = MAX_HOTSPOT_KICKS
        }
    }

    /**
     * This phone wouldn't let the app switch its hotspot: say so (with the reason, for the log and the owner)
     * and open the hotspot page, so it can be switched off and on by hand this time.
     */
    private fun onHotspotControlFailed(detail: String) {
        hotspotKicks = MAX_HOTSPOT_KICKS
        wirelessLog.log("hotspot switching not available: $detail")
        // The hotspot is already on: nothing for the owner to do, MFLink just waits for the head unit.
        if (hotspotIsOn()) return
        runCatching { android.widget.Toast.makeText(this, R.string.hotspot_turn_on_waiting, android.widget.Toast.LENGTH_LONG).show() }
        runCatching { dev.caraalink.ui.openHotspotSettings(this) }
    }

    /** The car went off: the hotspot goes off too (when it follows the car), so the next drive starts fresh. */
    private fun hotspotOffWithCar() {
        if (lanMode != AppSettings.LanMode.HOTSPOT || !AppSettings.hotspotFollowsCar(this) || !HotspotControl.canControl(this)) return
        wirelessLog.log("car off -- turning the hotspot off: ${HotspotControl.stop(this)}")
    }

    /**
     * The phone's Reconnect: drop whatever the wireless link is doing and start over at once, beginning
     * with the head unit's last address (no waiting for timeouts, no Wi-Fi toggling on the car).
     */
    private fun reconnectNow() {
        // Started with startForegroundService: be in the foreground whatever happens next.
        startForegroundWithMic(wireless = true)
        if (ConnectionStateHolder.snapshot.link == CarLink.CABLE) {
            wirelessLog.log("reconnect ignored: cable session active")
            return
        }
        wirelessLog.log("reconnect requested on the phone")
        val direct = wirelessTarget?.takeIf { !isHotspot }
        val mode = if (isHotspot) lanMode else AppSettings.lanMode(this)
        closeWireless(disconnect = false)
        // Reconnect on the hotspot: off-and-on too, as the Connect button does (when the app may).
        if (direct != null) beginWireless(direct) else beginHotspot(mode, restartHotspot = true)
    }

    /** Once a minute: no hotspot/Wi-Fi address twice in a row means the car is gone for now; stop searching. */
    private val lanWatch = object : Runnable {
        override fun run() {
            if (stopping || !isHotspot) return
            if (HotspotFinder.networkUp(this@UsbLinkForegroundService, lanMode == AppSettings.LanMode.SAME_WIFI)) {
                lanMissing = 0
            } else if (lanSeen && ++lanMissing >= 2 && carHost == null) {
                wirelessLog.log("no ${if (lanMode == AppSettings.LanMode.SAME_WIFI) "Wi-Fi" else "hotspot"} for 2 minutes -- stopping the search")
                endWireless(WirelessPhase.IDLE)
                return
            }
            handler.postDelayed(this, 60_000)
        }
    }

    private fun endWireless(phase: WirelessPhase) {
        wirelessLog.log("wireless ended: $phase")
        diag?.let { d ->
            if (phase == WirelessPhase.NOT_FOUND || phase == WirelessPhase.FAILED) {
                val v = d.verdict()
                wirelessLog.log("DIAGNOSIS (final, not connected): ${v.log} | switch head unit Wi-Fi off/on: ${v.toggleWifi} | ${d.summary()}")
                // Stays on the phone's Home after the search, next to "not found".
                ConnectionStateHolder.update { it.copy(lanVerdict = v) }
            }
            diag = null
        }
        ConnectionStateHolder.update { it.copy(wireless = phase) }
        if (watching && AppSettings.autoHotspotWatch(this)) {
            backToWatch()
            return
        }
        stopping = true
        stopSelfCleanly()
    }

    // ---- Always ready: wait for the phone's hotspot, then for the head unit on it ----------------------------

    private var watching = false
    private var apReceiverRegistered = false

    /** The phone's hotspot itself (ap0, swlan0, ...), not an ordinary Wi-Fi connection. */
    private fun hotspotIsOn(): Boolean = HotspotFinder.hotspotOn(this)

    /** Android says the hotspot went on or off (not a public broadcast, but every phone sends it). */
    private val apReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val state = intent.getIntExtra("wifi_state", -1)
            wirelessLog.log("hotspot state changed: $state")
            // 13 = on. Its address takes a moment to appear, so look a little later too.
            handler.removeCallbacks(watchPoll)
            handler.postDelayed(watchPoll, if (state == 13) 1_500 else 3_000)
        }
    }

    /** Every 15 s while waiting: the hotspot came on and nothing is running -> start waiting for the head unit. */
    private val watchPoll = object : Runnable {
        override fun run() {
            handler.removeCallbacks(this)
            if (!watching) return
            handler.postDelayed(this, WATCH_POLL_MS)
            val snap = ConnectionStateHolder.snapshot
            val busy = session != null || pendingAccessory != null || snap.link == CarLink.CABLE ||
                snap.phase == ConnectionPhase.STREAMING ||
                snap.wireless == WirelessPhase.SEARCHING || snap.wireless == WirelessPhase.CONNECTING ||
                snap.wireless == WirelessPhase.RECONNECTING
            if (busy || !hotspotIsOn()) return
            wirelessLog.log("hotspot is on -- waiting for the head unit to join (always ready)")
            beginHotspot(AppSettings.LanMode.HOTSPOT, fromWatch = true)
        }
    }

    /** Started from the app, the phone starting up, or the car's Bluetooth: wait quietly for the hotspot. */
    private fun startWatch() {
        if (!AppSettings.autoHotspotWatch(this)) {
            stopWatch()
            val snap = ConnectionStateHolder.snapshot
            val busy = session != null || snap.phase == ConnectionPhase.STREAMING || snap.wireless == WirelessPhase.SEARCHING ||
                snap.wireless == WirelessPhase.CONNECTING || snap.wireless == WirelessPhase.RECONNECTING
            if (!busy) { stopping = true; stopSelfCleanly() }
            return
        }
        // Already in the foreground (a drive is on): keep its types -- dropping the microphone would break voice search.
        if (fgTypes != 0) {
            runCatching { startForeground(NOTIFICATION_ID, buildNotification(ConnectionStateHolder.snapshot), fgTypes) }
        } else if (!startForegroundQuietly()) {
            return
        }
        enableWatch()
        handler.removeCallbacks(watchPoll)
        handler.post(watchPoll)
    }

    private fun enableWatch() {
        if (watching) return
        watching = true
        wirelessLog.log("always ready: waiting for the hotspot and the head unit")
        if (!apReceiverRegistered) {
            val filter = IntentFilter("android.net.wifi.WIFI_AP_STATE_CHANGED")
            // A system broadcast: exported so Android can deliver it (only the system sends this one).
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) registerReceiver(apReceiver, filter, Context.RECEIVER_EXPORTED)
            else registerReceiver(apReceiver, filter)
            apReceiverRegistered = true
        }
        handler.removeCallbacks(watchPoll)
        handler.postDelayed(watchPoll, WATCH_POLL_MS)
        refreshNotification()
    }

    private fun stopWatch() {
        watching = false
        handler.removeCallbacks(watchPoll)
        if (apReceiverRegistered) {
            runCatching { unregisterReceiver(apReceiver) }
            apReceiverRegistered = false
        }
    }

    /** A drive ended (car off, hotspot gone, nothing found): release everything but keep waiting. */
    private fun backToWatch() {
        if (cleaningUp) return
        cleaningUp = true
        try {
            releaseLinks()
        } finally {
            cleaningUp = false
        }
        stopping = false
        wirelessLog.log("back to waiting for the hotspot and the head unit")
        refreshNotification()
        handler.removeCallbacks(watchPoll)
        // A little later: if the hotspot is still on, wait for the head unit again; if it went, keep waiting for it.
        handler.postDelayed(watchPoll, WATCH_RESUME_MS)
    }

    private fun refreshNotification() {
        runCatching {
            getSystemService(android.app.NotificationManager::class.java)
                ?.notify(NOTIFICATION_ID, buildNotification(ConnectionStateHolder.snapshot))
        }
    }

    /**
     * Foreground without the microphone or location types, which Android refuses when started from the
     * background (phone start-up, the car's Bluetooth, the hotspot coming on). False if even that is refused.
     */
    private fun startForegroundQuietly(): Boolean = try {
        startForeground(NOTIFICATION_ID, buildNotification(ConnectionStateHolder.snapshot), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        fgTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        true
    } catch (e: Exception) {
        Log.w(TAG, "foreground start refused", e)
        phoneLog.log("always ready: Android refused to run in the background (${e.javaClass.simpleName})")
        stopWatch()
        stopSelf()
        false
    }

    private fun closeWireless(disconnect: Boolean) {
        cancelWirelessTimeout()
        lanDevice = null
        SocketTransport.lanOpen = false
        SocketTransport.onLanCar = null
        handler.removeCallbacks(lanWatch)
        handler.removeCallbacks(lanStepPoll)
        ConnectionStateHolder.update { it.copy(lanStep = null, lanHost = null) }
        releaseWifiLock()
        hotspotFinder?.stop()
        hotspotFinder = null
        SocketTransport.hotspotPeer = null
        SocketTransport.hotspotLocal = null
        wirelessLink?.let {
            if (disconnect) it.disconnect()
            it.close()
        }
        wirelessLink = null
        wirelessTarget = null
        connectingTo = null
        carHost = null
        reconnectUntil = 0L
    }

    private fun armWirelessTimeout(ms: Long, onTimeout: () -> Unit) {
        cancelWirelessTimeout()
        val r = Runnable { wirelessTimeout = null; onTimeout() }
        wirelessTimeout = r
        handler.postDelayed(r, ms)
    }

    private fun cancelWirelessTimeout() {
        wirelessTimeout?.let { handler.removeCallbacks(it) }
        wirelessTimeout = null
    }

    private fun notifyOpenToReconnect() {
        val name = wirelessTarget?.name ?: return
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_mf)
            .setContentTitle(getString(R.string.app_name))
            .setSubText(getString(R.string.made_by))
            .setContentText(getString(R.string.wireless_open_to_reconnect, name))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { getSystemService(NotificationManager::class.java).notify(OPEN_TO_RECONNECT_ID, n) }
    }

    /** Reconnects pass fresh=false, so a drive that's already going never gets the page. */
    // Off in this fork: no support page on the car before Android Auto.
    @Suppress("UNUSED_PARAMETER", "SimplifyBooleanWithConstants")
    private fun supportPageDue(fresh: Boolean): Boolean = false && fresh && dev.caraalink.aa.AaSessionProbe.active == null &&
        dev.caraalink.support.SupportAsk.isDue(AppSettings.supportHelped(this), AppSettings.supported(this),
            AppSettings.supportCarPageShownAt(this), System.currentTimeMillis(), dev.caraalink.support.SupportAsk.CAR_PAGE_INTERVAL_MS)

    /** Transport-level read/write failure, as opposed to a clean close or a real unplug. */
    private fun isTransportIoFailure(reason: String): Boolean =
        reason.contains("read failed", ignoreCase = true) || reason.contains("write failed", ignoreCase = true) ||
            reason.startsWith("watchdog")

    private fun scheduleTransportReconnect() {
        val accessory = pendingAccessory ?: return
        val qd = accessory.manufacturer == QdTransport.MANUFACTURER
        // QDLink keeps trying while plugged in; an unplug still stops the service through detachReceiver.
        if (!qd && transportReconnectAttempts >= MAX_TRANSPORT_RECONNECT_ATTEMPTS) {
            Log.w(TAG, "scheduleTransportReconnect: giving up after $transportReconnectAttempts attempts")
            stopSelfCleanly()
            return
        }
        transportReconnectAttempts++
        val delayMs = if (qd) QD_RECONNECT_DELAYS_MS[minOf(transportReconnectAttempts, QD_RECONNECT_DELAYS_MS.size) - 1]
            else TRANSPORT_RECONNECT_BASE_DELAY_MS * (1L shl (transportReconnectAttempts - 1))
        Log.i(TAG, "scheduleTransportReconnect: attempt $transportReconnectAttempts in ${delayMs}ms")
        val runnable = Runnable {
            transportReconnectRunnable = null
            if (!stopping) beginSession(accessory)
        }
        transportReconnectRunnable = runnable
        handler.postDelayed(runnable, delayMs)
    }

    private var cleaningUp = false

    private fun stopSelfCleanly() {
        // A session stopped in here reports ERROR, which reaches maybeScheduleReconnect and calls back in.
        if (cleaningUp) return
        cleaningUp = true
        try {
            cleanUp()
        } finally {
            cleaningUp = false
        }
    }

    private fun cleanUp() {
        stopWatch()
        releaseLinks()
        stopForeground(STOP_FOREGROUND_REMOVE)
        fgTypes = 0
        stopSelf()
    }

    /** Everything a drive holds: the session, the wireless search, Android Auto, the wake lock. */
    private fun releaseLinks() {
        transportReconnectRunnable?.let { handler.removeCallbacks(it) }
        transportReconnectRunnable = null
        closeWireless(disconnect = true)
        session?.stop()
        session = null
        // Wireless sessions leave Android Auto running for a handover; the service ending is the last owner.
        dev.caraalink.aa.AaSessionProbe.active?.stop()
        // Searching phases end with the service; NOT_FOUND, FAILED and WIFI_OFF stay for Home.
        ConnectionStateHolder.update {
            val active = it.wireless == WirelessPhase.SEARCHING || it.wireless == WirelessPhase.CONNECTING || it.wireless == WirelessPhase.RECONNECTING
            it.copy(link = CarLink.NONE, wireless = if (active) WirelessPhase.IDLE else it.wireless)
        }
        sniffer?.stop()
        adbProbe?.stop()
        adbProbe = null
        releaseWakeLock()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "caraalink:usb-link").apply {
            setReferenceCounted(false)
            acquire(/* no timeout — released explicitly on stop/destroy */)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(CHANNEL_ID, getString(R.string.fgs_channel), NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun updateNotification(snapshot: ConnectionSnapshot) {
        maybeScheduleReconnect(snapshot)
        // Stopping or stopped: a late state change (the closed session reporting ERROR a moment after) must not
        // post the notification again -- that left "Connection problem, trying again" behind with nothing running.
        if (stopping || cleaningUp || fgTypes == 0) return
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(snapshot))
    }

    private fun buildNotification(snapshot: ConnectionSnapshot): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this, 0,
            Intent(this, UsbLinkForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )

        // Drivers see this on every drive, so plain words; the raw error stays in the logs.
        val carName = wirelessTarget?.name ?: snapshot.carName ?: ""
        val statusText = when {
            watching && snapshot.link != CarLink.WIRELESS && snapshot.link != CarLink.CABLE ->
                getString(R.string.fgs_waiting_hotspot)
            snapshot.link == CarLink.WIRELESS && isHotspot &&
                (snapshot.wireless == WirelessPhase.SEARCHING || snapshot.wireless == WirelessPhase.CONNECTING) ->
                getString(R.string.fgs_waiting_head_unit)
            snapshot.link == CarLink.WIRELESS && snapshot.wireless == WirelessPhase.RECONNECTING ->
                getString(R.string.fgs_reconnecting_wireless, carName)
            snapshot.link == CarLink.WIRELESS && snapshot.phase == ConnectionPhase.STREAMING ->
                getString(R.string.fgs_connected_wireless, carName)
            else -> cableStatus(snapshot)
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_mf)
            .setContentTitle(getString(R.string.app_name))
            .setSubText(getString(R.string.made_by))
            .setContentText(statusText)
            .setOngoing(true)
            .setContentIntent(openAppIntent)
            .addAction(0, getString(R.string.fgs_stop), stopIntent)
            .build()
    }

    private fun cableStatus(snapshot: ConnectionSnapshot): String = when (snapshot.phase) {
        ConnectionPhase.STREAMING -> getString(R.string.fgs_connected)
        ConnectionPhase.ERROR -> getString(R.string.fgs_problem)
        ConnectionPhase.SNIFFING -> "Diagnostic sniffer running (${snapshot.bytesRead} bytes)"
        else -> getString(R.string.fgs_connecting)
    }

    companion object {
        private const val TAG = "UsbLinkForegroundService"
        private const val CHANNEL_ID = "usb_link"
        private const val NOTIFICATION_ID = 1
        private const val MAX_TRANSPORT_RECONNECT_ATTEMPTS = 4
        private const val TRANSPORT_RECONNECT_BASE_DELAY_MS = 2_000L
        /** QDLink ignores a cable session within 6 s of the last one (Shams-eldin's Emgrand Auto, from QDLink's code). */
        private val QD_RECONNECT_DELAYS_MS = longArrayOf(6_000, 6_000, 10_000, 30_000, 60_000)
        private const val OPEN_TO_RECONNECT_ID = 4
        private const val SEARCH_TIMEOUT_MS = 30_000L
        private const val MAX_CONNECT_FAILURES = 3
        private const val CONNECT_TIMEOUT_MS = 30_000L
        private const val RECONNECT_WINDOW_MS = 120_000L
        private const val HELLO_WAIT_MS = 3_000L

        const val ACTION_START_SNIFFER = "dev.caraalink.service.action.START_SNIFFER"
        const val ACTION_START_ADB_PROBE = "dev.caraalink.service.action.START_ADB_PROBE"
        const val ACTION_STOP = "dev.caraalink.service.action.STOP"
        const val ACTION_START_SESSION = "dev.caraalink.service.action.START_SESSION"
        /** A session that just failed stops the service; a leftover ERROR seen by a later update must not. */
        internal fun shouldStopOnError(previous: ConnectionPhase?, snapshot: ConnectionSnapshot): Boolean =
            snapshot.phase == ConnectionPhase.ERROR && previous != ConnectionPhase.ERROR && snapshot.link != CarLink.WIRELESS

        /** Null keeps trying: inside the mid-drive window a failed attempt goes back to scanning. */
        internal fun afterFailedAttempt(reconnectUntil: Long, now: Long): WirelessPhase? =
            if (now < reconnectUntil) null else WirelessPhase.FAILED

        const val ACTION_START_WIRELESS = "dev.caraalink.service.action.START_WIRELESS"
        const val ACTION_START_HOTSPOT = "dev.caraalink.service.action.START_HOTSPOT"
        /** Stands in for a Wi-Fi Direct MAC address while in hotspot mode. */
        const val HOTSPOT_ADDRESS = "hotspot"
        private const val HOTSPOT_SEARCH_MS = 120_000L
        /** After a drop on hotspot/same Wi-Fi: long enough for a tunnel or a head unit reboot, not a parked car all night. */
        /** Auto-reconnect on hotspot/same Wi-Fi: until the network goes away, at most this long. */
        private const val LAN_RECONNECT_MAX_MS = 3 * 60 * 60_000L
        /** First search with auto-reconnect on: time to start the car and let the head unit boot and join. */
        private const val LAN_SEARCH_MS = 5 * 60_000L
        /** Search started by the car's Bluetooth connecting; it ends sooner if that Bluetooth goes again. */
        private const val CAR_BT_SEARCH_MS = 20 * 60_000L
        /** Head unit gone without a Bluetooth sign: look for it this long (a stop to refuel), then give up. */
        private const val CAR_GONE_RECONNECT_MS = 10 * 60_000L
        private const val CAR_OFF_GRACE_MS = 90_000L
        /** After a silent mDNS: how long to keep asking the head unit before the search starts over. */
        private const val MDNS_WATCH_MS = 20_000L
        /** Head unit still on the hotspot after a drop (a phone call): stay ready this long at most. */
        private const val PRESENT_WAIT_MAX_MS = 60 * 60_000L
        private const val PRESENCE_CHECK_MS = 10_000L
        private const val MAX_HOTSPOT_KICKS = 2
        /** A device on the hotspot this long without answering as a head unit: restart the hotspot. */
        private const val KICK_SILENT_DEVICE_MS = 6_000L
        /** Nobody on the hotspot this long (a head unit joins within ~20 s): restart it once. */
        private const val KICK_NOTHING_MS = 30_000L
        const val EXTRA_FROM_CAR_BT = "from_car_bt"
        /** Connect tapped on the phone: restart the hotspot right away if it is already on. */
        const val EXTRA_RESTART_HOTSPOT = "restart_hotspot"
        const val EXTRA_LAN_MODE = "lan_mode"
        const val LAN_HOTSPOT = "hotspot"
        const val LAN_SAME_WIFI = "same_wifi"
        const val ACTION_START_MIRROR = "dev.caraalink.service.action.START_MIRROR"
        /** Opens YouTube or Radio on the car screen ([EXTRA_CAR_APP]). */
        const val ACTION_CAR_APP = "dev.caraalink.service.action.CAR_APP"
        /** The phone's Reconnect button: start the hotspot / same Wi-Fi connection over right away. */
        const val ACTION_RECONNECT = "dev.caraalink.service.action.RECONNECT"

        /** Always ready: wait in the background for the hotspot, then connect when the head unit joins it. */
        const val ACTION_WATCH_HOTSPOT = "dev.caraalink.service.action.WATCH_HOTSPOT"
        private const val WATCH_POLL_MS = 15_000L
        private const val WATCH_RESUME_MS = 20_000L

        /** Starts waiting (if the owner keeps "always ready" on); safe to call often. */
        fun watchHotspot(context: Context) {
            if (!AppSettings.autoHotspotWatch(context)) return
            runCatching {
                androidx.core.content.ContextCompat.startForegroundService(
                    context, Intent(context, UsbLinkForegroundService::class.java).setAction(ACTION_WATCH_HOTSPOT),
                )
            }.onFailure { Log.w(TAG, "always ready: could not start", it) }
        }
        const val EXTRA_CAR_APP = "car_app"
        const val CAR_APP_YOUTUBE = "youtube"
        const val CAR_APP_RADIO = "radio"
        const val ACTION_STOP_MIRROR = "dev.caraalink.service.action.STOP_MIRROR"
        const val EXTRA_MIRROR_CODE = "mirror_code"
        const val EXTRA_MIRROR_DATA = "mirror_data"
        const val EXTRA_CAR_ADDRESS = "car_address"
        const val EXTRA_CAR_NAME = "car_name"
    }
}
