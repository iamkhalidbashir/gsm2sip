package com.callagent.gateway.phonegateway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class GatewayHttpTest {
    @Test
    fun controlAndMediaUseSeparateDispatchersThatNeverQueueWebSockets() {
        val control = GatewayHttp.client.dispatcher
        val media = GatewayHttp.mediaClient.dispatcher
        assertSame(GatewayHttp.controlDispatcher, control)
        assertSame(GatewayHttp.mediaDispatcher, media)
        assertNotSame(control, media)
        for (d in listOf(control, media)) {
            assertEquals(64, d.maxRequests)
            assertEquals(16, d.maxRequestsPerHost)
        }
    }

    @Test
    fun timeoutsAndPingsAreUnchanged() {
        assertEquals(0, GatewayHttp.client.readTimeoutMillis)
        assertEquals(10_000, GatewayHttp.client.connectTimeoutMillis)
        assertEquals(0, GatewayHttp.client.pingIntervalMillis)
        assertEquals(10_000, GatewayHttp.mediaClient.connectTimeoutMillis)
        assertEquals(10_000, GatewayHttp.mediaClient.pingIntervalMillis)
        assertSame(GatewayHttp.client.connectionPool, GatewayHttp.mediaClient.connectionPool)
    }

    @Test
    fun dispatcherStatsReportBothDispatchers() {
        assertEquals(
            "dispatcher control running=0 queued=0 | media running=0 queued=0",
            GatewayHttp.dispatcherStats(),
        )
    }
}
