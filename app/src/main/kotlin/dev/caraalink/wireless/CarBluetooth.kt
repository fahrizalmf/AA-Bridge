package dev.caraalink.wireless

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import dev.caraalink.R
import dev.caraalink.connection.CarLink
import dev.caraalink.connection.ConnectionStateHolder
import dev.caraalink.diagnostics.DiagnosticLogger
import dev.caraalink.service.UsbLinkForegroundService
import dev.caraalink.settings.AppSettings

/**
 * The car's Bluetooth as the sign of the driver getting in or the car switching off. Getting in: the phone
 * joins the head unit's Bluetooth (calls, music), so AA Bridge starts looking for the head unit on the
 * hotspot by itself, with no app to open. Switching off: that Bluetooth drops, so the radio and music stop
 * at once instead of carrying on from the phone's speaker while the Wi-Fi link times out.
 *
 * Which Bluetooth device is the car is learned while a car session streams ([learn]); before that, a device
 * that calls itself car audio or a hands-free kit counts.
 */
object CarBluetooth {
    private const val TAG = "CarBluetooth"
    private const val CHANNEL = "car_detected"
    private const val NOTIFICATION_ID = 4107

    /** BluetoothClass.Device values (kept here as numbers so [isCar] is a plain, tested function). */
    const val CLASS_CAR_AUDIO = 0x0420
    const val CLASS_HANDSFREE = 0x0408

    /** The car's Bluetooth right now, as last heard: true / false, or null when not known yet. */
    @Volatile var carConnected: Boolean? = null

    /** Set by the service while it runs: the car's Bluetooth dropped. Main thread. */
    @Volatile var onCarGone: (() -> Unit)? = null

    // Lazy, so the plain functions here can be unit-tested off Android.
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** A learned head unit; or, until one is learned, anything that says it is car audio or hands-free. */
    fun isCar(address: String?, deviceClass: Int?, known: Set<String>): Boolean {
        if (address != null && address in known) return true
        return when (deviceClass) {
            CLASS_CAR_AUDIO -> true
            CLASS_HANDSFREE -> known.isEmpty()
            else -> false
        }
    }

    fun hasPermission(context: Context) = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        context.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    /** Called when the car's Bluetooth connects: start the wireless connection the way it last worked. */
    fun onCarConnected(context: Context, name: String) {
        carConnected = true
        if (!AppSettings.startWithCarBluetooth(context) || !AppSettings.setupComplete(context)) return
        if (ConnectionStateHolder.snapshot.link != CarLink.NONE) return
        val directCar = AppSettings.wirelessCar(context)
        val intent = Intent(context, UsbLinkForegroundService::class.java)
        if (AppSettings.lanLastUsed(context) || directCar == null) {
            val extra = if (AppSettings.lanMode(context) == AppSettings.LanMode.SAME_WIFI) UsbLinkForegroundService.LAN_SAME_WIFI
                else UsbLinkForegroundService.LAN_HOTSPOT
            intent.setAction(UsbLinkForegroundService.ACTION_START_HOTSPOT).putExtra(UsbLinkForegroundService.EXTRA_LAN_MODE, extra)
                .putExtra(UsbLinkForegroundService.EXTRA_FROM_CAR_BT, true)
        } else {
            intent.setAction(UsbLinkForegroundService.ACTION_START_WIRELESS)
        }
        DiagnosticLogger(context, "phone").log("car Bluetooth '$name' connected -- starting ${intent.action?.substringAfterLast('.')}")
        try {
            context.startForegroundService(intent)
        } catch (e: IllegalStateException) {
            // Android 12+ won't start it from the background unless battery optimisation is off for the app:
            // a tap on this notification starts it instead.
            Log.w(TAG, "background start refused -- offering a notification", e)
            offerTap(context, intent)
        } catch (e: SecurityException) {
            Log.w(TAG, "background start refused", e)
            offerTap(context, intent)
        }
    }

    private fun offerTap(context: Context, intent: Intent) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.car_bt_channel), NotificationManager.IMPORTANCE_HIGH))
        val tap = PendingIntent.getForegroundService(context, 7, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_bridge)
            .setContentTitle(context.getString(R.string.car_bt_detected_title))
            .setContentText(context.getString(R.string.car_bt_detected_text))
            .setContentIntent(tap)
            .setAutoCancel(true)
            .setTimeoutAfter(10 * 60_000L)
            .build()
        runCatching { nm.notify(NOTIFICATION_ID, n) }
    }

    fun clearOffer(context: Context) {
        runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) }
    }

    /** The car's Bluetooth dropped: tell the running service, if any. */
    fun onCarDisconnected(context: Context, name: String) {
        carConnected = false
        clearOffer(context)
        val gone = onCarGone ?: return
        DiagnosticLogger(context, "phone").log("car Bluetooth '$name' disconnected")
        main.post { gone() }
    }

    /**
     * While a car session streams, the phone's connected Bluetooth audio devices are the car's head unit:
     * remember them, so the next drive starts by itself and the car switching off is noticed at once.
     */
    fun learn(context: Context, logger: DiagnosticLogger?) {
        if (!hasPermission(context)) return
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return
        for (profile in listOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET)) {
            runCatching {
                adapter.getProfileProxy(context.applicationContext, object : BluetoothProfile.ServiceListener {
                    override fun onServiceConnected(p: Int, proxy: BluetoothProfile) {
                        val found = runCatching { proxy.connectedDevices.map { it.address } }.getOrDefault(emptyList())
                        if (found.isNotEmpty() && !AppSettings.carBluetooth(context).containsAll(found)) {
                            AppSettings.addCarBluetooth(context, found)
                            logger?.log("car Bluetooth learned: ${found.size} device(s)")
                        }
                        runCatching { adapter.closeProfileProxy(p, proxy) }
                    }

                    override fun onServiceDisconnected(p: Int) {}
                }, profile)
            }
        }
    }
}

/** Bluetooth connect/disconnect broadcasts (allowed to wake a manifest receiver). */
class CarBluetoothReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!CarBluetooth.hasPermission(context)) return
        val device: BluetoothDevice = (if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }) ?: return
        val (address, deviceClass, name) = try {
            Triple(device.address, device.bluetoothClass?.deviceClass, device.name ?: device.address)
        } catch (e: SecurityException) {
            return
        }
        if (!CarBluetooth.isCar(address, deviceClass, AppSettings.carBluetooth(context))) return
        when (intent.action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> CarBluetooth.onCarConnected(context, name)
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> CarBluetooth.onCarDisconnected(context, name)
        }
    }
}
