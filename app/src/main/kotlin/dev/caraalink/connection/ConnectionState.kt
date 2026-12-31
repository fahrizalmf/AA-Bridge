package dev.caraalink.connection

import dev.caraalink.wireless.NearbyDevice
import dev.caraalink.wireless.RememberedCar

/**
 * Lifecycle state of the USB link to the head unit. Shared between the
 * foreground service, the connection-diagnostics screen, and the USB
 * sniffer — all three read/update this instead of keeping their own copy.
 */
enum class ConnectionPhase {
    DISCONNECTED,
    ATTACHED,
    SNIFFING,
    STREAMING,
    RECONNECTING,
    ERROR,
}

enum class CarLink { NONE, CABLE, WIRELESS }

/** Wireless progress for Home; IDLE once connected or when nothing is happening. */
enum class WirelessPhase { IDLE, SEARCHING, CONNECTING, NOT_FOUND, FAILED, RECONNECTING, WIFI_OFF }

/** Hotspot / same Wi-Fi, step by step, for the phone's checklist. */
enum class LanStep {
    /** The phone has no hotspot (or Wi-Fi) up yet. */
    NO_NETWORK,
    /** The network is up; the head unit hasn't shown up on it. */
    WAITING_FOR_CAR,
    /**
     * Something joined the hotspot ([ConnectionSnapshot.lanHost]) but doesn't answer as a head unit yet:
     * usually the head unit on the Wi-Fi with its phone-link app not in wireless mode.
     */
    DEVICE_ON_NETWORK,
    /** The head unit answered; saying hello / waiting for it to connect back. */
    CAR_FOUND,
    /**
     * The head unit's link port answers but it ignores the hello: its phone-link screen (EasyConnection /
     * CarbitLink) isn't open on the head unit. Opening that screen connects; MFLink keeps saying hello.
     */
    CAR_NOT_READY,
}

data class ConnectionSnapshot(
    val phase: ConnectionPhase = ConnectionPhase.DISCONNECTED,
    val accessoryManufacturer: String? = null,
    val accessoryModel: String? = null,
    val bytesRead: Long = 0,
    val bytesWritten: Long = 0,
    val lastError: String? = null,
    val reconnectAttempts: Int = 0,
    val carName: String? = null,
    val link: CarLink = CarLink.NONE,
    val wireless: WirelessPhase = WirelessPhase.IDLE,
    /** A device with the remembered car's name but another address, offered as a one-tap choice. */
    val suggestion: NearbyDevice? = null,
    /** The car the wireless search is for; kept after NOT_FOUND or FAILED so Try again retries it. */
    val target: RememberedCar? = null,
    /** Hotspot / same Wi-Fi only: how far the connection got, and the head unit's address once found. */
    val lanStep: LanStep? = null,
    val lanHost: String? = null,
    /** Hotspot way: why it hasn't connected yet, and whether the head unit's Wi-Fi needs switching off and on. */
    val lanVerdict: dev.caraalink.wireless.HotspotVerdict? = null,
    /** The official CarbitLink-EasyConnection app is installed on this phone (it can hold the head unit). */
    val officialAppInstalled: Boolean = false,
)

/**
 * Process-wide holder for [ConnectionSnapshot]. No persistence, no
 * cross-process IPC — just a shared in-memory spot so the service and the UI
 * agree on current state without wiring a bound-service interface for what's
 * still an early scaffold.
 */
object ConnectionStateHolder {
    @Volatile
    var snapshot: ConnectionSnapshot = ConnectionSnapshot()
        private set

    private val listeners = mutableListOf<(ConnectionSnapshot) -> Unit>()

    @Synchronized
    fun update(transform: (ConnectionSnapshot) -> ConnectionSnapshot) {
        snapshot = transform(snapshot)
        listeners.toList().forEach { it(snapshot) }
    }

    @Synchronized
    fun addListener(listener: (ConnectionSnapshot) -> Unit) {
        listeners.add(listener)
    }

    @Synchronized
    fun removeListener(listener: (ConnectionSnapshot) -> Unit) {
        listeners.remove(listener)
    }
}
