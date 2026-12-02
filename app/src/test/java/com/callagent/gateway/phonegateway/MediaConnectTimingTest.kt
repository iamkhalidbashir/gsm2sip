package com.callagent.gateway.phonegateway

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class MediaConnectTimingTest {
    private var now = 1_000L
    private val timing = MediaConnectTiming { now }

    @Test
    fun stillQueuedInDispatcher() {
        now += 15_000
        assertEquals(
            "media timing: host=h queued=pending dns=- connect=- tls=- resp101=- total=15000ms stage=queued",
            timing.summary("h"),
        )
    }

    @Test
    fun fullHandshakeReportsEachPhase() {
        now += 3; timing.onDispatched()
        timing.onDnsStart(); now += 20; timing.onDnsEnd(2)
        now += 40; timing.onTlsStart()
        now += 90; timing.onTlsEnd()
        now += 160; timing.onResponseHeaders(101)
        now += 2
        assertEquals(
            "media timing: host=h queued=3ms dns=20ms(addrs=2) connect=40ms tls=90ms resp101=160ms(HTTP 101) " +
                "total=315ms stage=done",
            timing.summary("h"),
        )
    }

    @Test
    fun stuckInConnectIsVisible() {
        timing.onDispatched()
        timing.onDnsStart(); now += 5; timing.onDnsEnd(1)
        now += 10_000
        assertEquals(
            "media timing: host=h queued=0ms dns=5ms(addrs=1) connect=pending tls=- resp101=- total=10005ms stage=connect",
            timing.summary("h"),
        )
    }

    @Test
    fun missingHandshakeCallbackFoldsTlsIntoResponse() {
        timing.onDispatched(); timing.onDnsStart(); timing.onDnsEnd(1)
        now += 30; timing.onTlsStart()
        now += 250; timing.onResponseHeaders(101)
        assertEquals(
            "media timing: host=h queued=0ms dns=0ms(addrs=1) connect=30ms tls=? resp101=250ms(incl tls)(HTTP 101) " +
                "total=280ms stage=done",
            timing.summary("h"),
        )
    }

    @Test
    fun failureCarriesClassNameOnly() {
        timing.onDispatched(); timing.onDnsStart()
        now += 7; timing.onFailed(IOException("wss://host/secret/TOKEN"))
        assertEquals(
            "media timing: host=h queued=0ms dns=pending connect=- tls=- resp101=- total=7ms stage=failed error=IOException@7ms",
            timing.summary("h"),
        )
    }
}
