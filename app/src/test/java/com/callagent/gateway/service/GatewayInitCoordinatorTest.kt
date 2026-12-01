package com.callagent.gateway.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayInitCoordinatorTest {
    @Test
    fun secondStartDuringInitIsSkipped() {
        val c = GatewayInitCoordinator()
        assertNotNull(c.beginStart())
        assertNull(c.beginStart())
    }

    @Test
    fun startWhileRunningIsSkipped() {
        val c = GatewayInitCoordinator()
        val gen = c.beginStart()!!
        assertTrue(c.publish(gen) {})
        c.finish(gen)
        assertNull(c.beginStart())
    }

    @Test
    fun reconnectBetweenBeginAndFinishOfStartCannotStickTheFlag() {
        val c = GatewayInitCoordinator()
        val startGen = c.beginStart()!!
        assertNull(c.beginReconnect()) // refused: the start's init is in flight
        c.finish(startGen)
        assertFalse(c.initInFlight)
        assertNotNull(c.beginReconnect()) // later reconnects still work
    }

    @Test
    fun finishWithAnOldGenerationDoesNotClearTheNewInitsFlag() {
        val c = GatewayInitCoordinator()
        val old = c.beginStart()!!
        c.stop()
        val fresh = c.beginStart()!!
        c.finish(old)
        assertTrue(c.initInFlight)
        c.finish(fresh)
        assertFalse(c.initInFlight)
    }

    @Test
    fun stopAfterPublishDiscardsTheLateStartViaStaleCheck() {
        val c = GatewayInitCoordinator()
        val gen = c.beginStart()!!
        var installed = 0
        assertTrue(c.publish(gen) { installed++ })
        assertTrue(c.stop())
        assertTrue(c.isStale(gen)) // the init thread's re-check after start() sees this
        assertEquals(1, installed)
        assertFalse(c.hasClient)
    }

    @Test
    fun staleInitCannotPublishAfterStop() {
        val c = GatewayInitCoordinator()
        val gen = c.beginStart()!!
        c.stop()
        var installed = 0
        assertFalse(c.publish(gen) { installed++ })
        assertEquals(0, installed)
    }

    @Test
    fun stopDuringInitThenNextStartProceeds() {
        val c = GatewayInitCoordinator()
        val old = c.beginStart()!!
        assertTrue(c.stop())
        val next = c.beginStart()
        assertNotNull(next)
        assertTrue(next != old)
        assertFalse(c.isStopped)
        assertTrue(c.isStale(old))
    }

    @Test
    fun reconnectIsRefusedWhenStoppedAndStopIsIdempotent() {
        val c = GatewayInitCoordinator()
        assertTrue(c.stop())
        assertFalse(c.stop())
        assertNull(c.beginReconnect())
    }

    @Test
    fun reconnectAfterRunningClientProceedsAndSupersedesIt() {
        val c = GatewayInitCoordinator()
        val gen = c.beginStart()!!
        c.publish(gen) {}
        c.finish(gen)
        val re = c.beginReconnect()
        assertNotNull(re)
        assertFalse(c.hasClient)
        assertTrue(c.isStale(gen))
    }
}
