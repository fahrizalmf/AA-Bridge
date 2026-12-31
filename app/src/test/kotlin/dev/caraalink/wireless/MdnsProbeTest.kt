package dev.caraalink.wireless

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class MdnsProbeTest {
    private fun name(out: ByteArrayOutputStream, vararg labels: String) {
        for (l in labels) { out.write(l.length); out.write(l.toByteArray()) }
        out.write(0)
    }

    private fun u16(out: ByteArrayOutputStream, v: Int) { out.write(v shr 8); out.write(v and 0xFF) }

    /** A response as a head unit sends it: question echoed, PTR answer, SRV + TXT additional, with compression. */
    private fun response(): ByteArray {
        val o = ByteArrayOutputStream()
        u16(o, 0x1234); u16(o, 0x8400); u16(o, 1); u16(o, 1); u16(o, 0); u16(o, 2)
        val serviceAt = o.size()
        name(o, "_EasyConn", "_tcp", "local"); u16(o, 12); u16(o, 1)
        // PTR answer: name = pointer to the service, data = "EasyConn" + pointer
        u16(o, 0xC000 or serviceAt); u16(o, 12); u16(o, 1); u16(o, 0); u16(o, 120)
        val instanceData = ByteArrayOutputStream().apply { write(8); write("EasyConn".toByteArray()); u16(this, 0xC000 or serviceAt) }.toByteArray()
        u16(o, instanceData.size)
        val instanceAt = o.size()
        o.write(instanceData)
        // SRV: name = pointer to instance; priority 0 weight 0 port 10931 target "hu.local"
        u16(o, 0xC000 or instanceAt); u16(o, 33); u16(o, 0x8001); u16(o, 0); u16(o, 120)
        val srv = ByteArrayOutputStream().apply { u16(this, 0); u16(this, 0); u16(this, 10931); name(this, "hu", "local") }.toByteArray()
        u16(o, srv.size); o.write(srv)
        // TXT
        u16(o, 0xC000 or instanceAt); u16(o, 16); u16(o, 0x8001); u16(o, 0); u16(o, 120)
        val t1 = "packagename=net.easyconn.carman.wws".toByteArray()
        val t2 = "10930 already connected by another channel after response".toByteArray()
        u16(o, 2 + t1.size + t2.size)
        o.write(t1.size); o.write(t1); o.write(t2.size); o.write(t2)
        return o.toByteArray()
    }

    @Test fun parsesPortPackageAndStatus() {
        val r = MdnsProbe.parse(response())!!
        assertEquals(10931, r.port)
        assertEquals("net.easyconn.carman.wws", r.packageName)
        assertTrue(r.busy)
        assertEquals("EasyConn._EasyConn._tcp.local", r.instance)
    }

    @Test fun queryIsAPtrQuestion() {
        val q = MdnsProbe.buildQuery(MdnsProbe.SERVICE, 7)
        assertEquals(12 + 1 + 9 + 1 + 4 + 1 + 5 + 1 + 4, q.size)
        assertEquals(12, q[q.size - 3].toInt())
    }

    @Test fun emptyOrGarbageIsNull() {
        assertNull(MdnsProbe.parse(ByteArray(5)))
        assertNull(MdnsProbe.parse(MdnsProbe.buildQuery(MdnsProbe.SERVICE, 1)))
    }
}
