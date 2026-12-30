package dev.caraalink.wireless

/** Which of the phone's network interfaces can be its Wi-Fi hotspot (pure, so it is unit-tested). */
object HotspotNet {
    /** Logged for a device that is on the hotspot but silent on the hello port. */
    val DIAGNOSTIC_PORTS = listOf(10920, 10921, 10922, 10930, 10931, 5555, 8080, 7000)

    /** Interfaces that can't be the hotspot: mobile data, VPNs, Wi-Fi Direct (handled elsewhere). */
    private val EXCLUDED = listOf("rmnet", "ccmni", "v4-", "tun", "ppp", "dummy", "ifb", "radio", "p2p", "lo", "seth", "clat", "ipsec", "epdg")

    /** Names Android and phone makers give the hotspot: ap0 (Pixel), swlan0 (Samsung), wlan1/wlan2, softap. */
    fun isLikelyHotspot(name: String): Boolean =
        name.startsWith("ap") || name.startsWith("swlan") || name.startsWith("softap") || name == "wlan1" || name == "wlan2"

    /** Private IPv4 on a non-excluded interface. wlan0 stays in: some phones run the hotspot on it. */
    fun isHotspotCandidate(name: String, address: String): Boolean {
        if (EXCLUDED.any { name.startsWith(it) }) return false
        val parts = address.split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size != 4) return false
        return parts[0] == 10 || (parts[0] == 172 && parts[1] in 16..31) || (parts[0] == 192 && parts[1] == 168)
    }
}
