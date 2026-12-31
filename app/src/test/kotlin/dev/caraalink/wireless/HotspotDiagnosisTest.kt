package dev.caraalink.wireless

import org.junit.Assert.assertEquals
import org.junit.Test

class HotspotDiagnosisTest {
    private var clock = 0L
    private fun diag() = HotspotDiagnosis { clock }

    @Test fun hotspotOffWins() {
        val d = diag()
        d.hotspotOn = false
        d.port("10.0.0.5")
        assertEquals(HotspotVerdict.HOTSPOT_OFF, d.verdict())
    }

    @Test fun nothingOnHotspotOnlyAfterFirstLook() {
        clock = 0L
        val d = diag()
        assertEquals(HotspotVerdict.LOOKING, d.verdict())
        clock = HotspotDiagnosis.FIRST_LOOK_MS
        assertEquals(HotspotVerdict.NOT_ON_HOTSPOT, d.verdict())
        assertEquals(HotspotVerdict.Toggle.YES, d.verdict().toggleWifi)
    }

    @Test fun deviceWithClosedPortMeansLinkAppClosed() {
        val d = diag()
        d.device("10.0.0.5")
        assertEquals(HotspotVerdict.LINK_APP_CLOSED, d.verdict())
    }

    @Test fun ignoredHelloBecomesStuckAfterAWhile() {
        clock = 0L
        val d = diag()
        d.port("10.0.0.5")
        d.hello(reply = false, connectBack = false)
        assertEquals(HotspotVerdict.HELLO_IGNORED, d.verdict())
        assertEquals(HotspotVerdict.Toggle.TRY_FIRST, d.verdict().toggleWifi)
        clock = HotspotDiagnosis.IGNORED_LONG_MS
        d.hello(reply = false, connectBack = false)
        assertEquals(HotspotVerdict.HELLO_IGNORED_LONG, d.verdict())
    }

    @Test fun replyWithoutConnectBack() {
        val d = diag()
        d.port("10.0.0.5")
        d.hello(reply = true, connectBack = false)
        assertEquals(HotspotVerdict.NO_CONNECT_BACK, d.verdict())
    }

    @Test fun connectedThenDropped() {
        val d = diag()
        d.port("10.0.0.5")
        d.hello(reply = true, connectBack = true)
        assertEquals(HotspotVerdict.LOOKING, d.verdict())
        d.dropped()
        assertEquals(HotspotVerdict.DROPPED_EARLY, d.verdict())
    }

    @Test fun silentMdnsMeansLinkScreenClosed() {
        val d = diag()
        d.port("10.0.0.5")
        d.mdns(answered = false)
        d.hello(reply = false, connectBack = false)
        assertEquals(HotspotVerdict.LINK_SCREEN_CLOSED, d.verdict())
    }

    @Test fun busyRecordWins() {
        val d = diag()
        d.port("10.0.0.5")
        d.mdns(answered = true, busy = true)
        d.hello(reply = false, connectBack = false)
        assertEquals(HotspotVerdict.HEAD_UNIT_BUSY, d.verdict())
    }
}
