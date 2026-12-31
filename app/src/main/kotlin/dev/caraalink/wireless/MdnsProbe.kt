package dev.caraalink.wireless

import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer

/**
 * Asks the head unit directly (unicast to its port 5353) for its `_EasyConn._tcp` mDNS record.
 *
 * Android's own mDNS browsing doesn't reach devices on the phone's hotspot (seen on a Samsung with
 * Android 17: never a single record), yet the record says the most useful things: the port the head unit
 * takes the hello on, the package name it expects, and -- other projects found -- status text such as
 * "wifi ap is open, start mdns discovery" or "already connected by another channel". A head unit that
 * doesn't answer at all has its phone-link screen closed: it only advertises while that screen is up.
 * This is the "legacy unicast" form of mDNS (a query from an ordinary port, answered to that port).
 */
object MdnsProbe {
    const val SERVICE = "_EasyConn._tcp.local"

    data class Record(
        val instance: String?,
        val port: Int?,
        val txt: Map<String, String>,
        /** TXT strings that aren't key=value (some head units put plain status lines there). */
        val txtLines: List<String>,
    ) {
        /** The package name the head unit expects in the hello, when its record names one. */
        val packageName: String? get() = txt.entries.firstOrNull { it.key.equals("packagename", true) }?.value?.takeIf { it.isNotBlank() }

        /** The head unit says it is already busy with another phone or channel. */
        val busy: Boolean get() = (txt.values + txtLines).any { it.contains("already connected", ignoreCase = true) }

        fun describe(): String =
            "instance=${instance ?: "-"} port=${port ?: "-"} txt=" +
                (txt.entries.joinToString(", ") { "${it.key}=${it.value}" } + txtLines.joinToString(", ", prefix = if (txt.isNotEmpty() && txtLines.isNotEmpty()) ", " else ""))
                    .ifEmpty { "-" }
    }

    /** The record, or null when the head unit didn't answer (phone-link screen closed, or no mDNS). Network: background thread. */
    fun query(host: String, service: String = SERVICE, timeoutMs: Int = 1_200, tries: Int = 2): Record? = runCatching {
        DatagramSocket().use { s ->
            s.soTimeout = timeoutMs
            val q = buildQuery(service, id = (System.nanoTime() and 0xFFFF).toInt())
            val target = InetSocketAddress(InetAddress.getByName(host), 5353)
            repeat(tries) {
                s.send(DatagramPacket(q, q.size, target))
                val buf = ByteArray(4096)
                val p = DatagramPacket(buf, buf.size)
                val got = runCatching { s.receive(p); true }.getOrDefault(false)
                if (got) parse(buf.copyOf(p.length), service)?.let { return@runCatching it }
            }
            null
        }
    }.getOrNull()

    /** A standard DNS query for [service] PTR records. */
    fun buildQuery(service: String, id: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf((id shr 8).toByte(), id.toByte(), 0, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        for (label in service.trimEnd('.').split('.')) {
            val b = label.toByteArray()
            out.write(b.size)
            out.write(b)
        }
        out.write(0)
        out.write(byteArrayOf(0, 12, 0, 1)) // PTR, IN
        return out.toByteArray()
    }

    /** Pulls PTR / SRV / TXT out of a DNS response; null when it holds nothing for [service]. */
    fun parse(msg: ByteArray, service: String = SERVICE): Record? {
        if (msg.size < 12) return null
        val bb = ByteBuffer.wrap(msg)
        val qd = bb.getShort(4).toInt() and 0xFFFF
        val records = (bb.getShort(6).toInt() and 0xFFFF) + (bb.getShort(8).toInt() and 0xFFFF) + (bb.getShort(10).toInt() and 0xFFFF)
        var pos = 12
        repeat(qd) {
            pos = skipName(msg, pos) + 4
            if (pos > msg.size) return null
        }
        var instance: String? = null
        var port: Int? = null
        val txt = LinkedHashMap<String, String>()
        val lines = ArrayList<String>()
        val wanted = service.trimEnd('.').lowercase()
        repeat(records) {
            if (pos + 1 > msg.size) return@repeat
            val (name, afterName) = readName(msg, pos)
            if (afterName + 10 > msg.size) return@repeat
            val type = ((msg[afterName].toInt() and 0xFF) shl 8) or (msg[afterName + 1].toInt() and 0xFF)
            val len = ((msg[afterName + 8].toInt() and 0xFF) shl 8) or (msg[afterName + 9].toInt() and 0xFF)
            val data = afterName + 10
            if (data + len > msg.size) return@repeat
            val lname = name.lowercase()
            when (type) {
                12 -> if (lname == wanted) instance = readName(msg, data).first // PTR
                33 -> if (lname.endsWith(wanted) && len >= 6) { // SRV: priority, weight, port, target
                    port = ((msg[data + 4].toInt() and 0xFF) shl 8) or (msg[data + 5].toInt() and 0xFF)
                    if (instance == null) instance = name
                }
                16 -> if (lname.endsWith(wanted)) { // TXT: length-prefixed strings
                    var p = data
                    while (p < data + len) {
                        val l = msg[p].toInt() and 0xFF
                        if (p + 1 + l > data + len) break
                        val s = String(msg, p + 1, l, Charsets.UTF_8)
                        val eq = s.indexOf('=')
                        if (eq > 0) txt[s.substring(0, eq)] = s.substring(eq + 1) else if (s.isNotBlank()) lines += s
                        p += 1 + l
                    }
                }
            }
            pos = data + len
        }
        if (instance == null && port == null && txt.isEmpty() && lines.isEmpty()) return null
        return Record(instance, port, txt, lines)
    }

    private fun skipName(msg: ByteArray, start: Int): Int {
        var p = start
        while (p < msg.size) {
            val l = msg[p].toInt() and 0xFF
            if (l == 0) return p + 1
            if (l and 0xC0 == 0xC0) return p + 2
            p += 1 + l
        }
        return msg.size
    }

    /** A (possibly compressed) DNS name at [start], and where the record continues after it. */
    private fun readName(msg: ByteArray, start: Int): Pair<String, Int> {
        val labels = ArrayList<String>()
        var p = start
        var end = -1
        var jumps = 0
        while (p < msg.size && jumps < 16) {
            val l = msg[p].toInt() and 0xFF
            when {
                l == 0 -> { if (end < 0) end = p + 1; break }
                l and 0xC0 == 0xC0 -> {
                    if (p + 1 >= msg.size) break
                    if (end < 0) end = p + 2
                    p = ((l and 0x3F) shl 8) or (msg[p + 1].toInt() and 0xFF)
                    jumps++
                }
                else -> {
                    if (p + 1 + l > msg.size) break
                    labels += String(msg, p + 1, l, Charsets.UTF_8)
                    p += 1 + l
                }
            }
        }
        if (end < 0) end = msg.size
        return labels.joinToString(".") to end
    }
}
