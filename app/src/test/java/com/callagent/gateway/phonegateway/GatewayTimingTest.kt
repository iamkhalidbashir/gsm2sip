package com.callagent.gateway.phonegateway

import org.junit.Assert.assertEquals
import org.junit.Test

class GatewayTimingTest {
    @Test
    fun backoffFollowsSequenceAndCapsAtSixtySeconds() {
        val b = GatewayBackoff(random = { 0.5 })
        val seq = (1..8).map { b.nextDelayMs() }
        assertEquals(listOf(1000L, 2000L, 5000L, 10000L, 30000L, 60000L, 60000L, 60000L), seq)
    }

    @Test
    fun backoffResetRestartsSequence() {
        val b = GatewayBackoff(random = { 0.5 })
        repeat(4) { b.nextDelayMs() }
        b.reset()
        assertEquals(1000L, b.nextDelayMs())
    }

    @Test
    fun heartbeatPingsEveryFifteenSeconds() {
        val h = GatewayHeartbeat()
        h.reset(0)
        assertEquals(GatewayHeartbeat.Action.NONE, h.poll(14_000))
        assertEquals(GatewayHeartbeat.Action.SEND_PING, h.poll(15_000))
        assertEquals(GatewayHeartbeat.Action.NONE, h.poll(16_000))
        h.onReceived(20_000)
        assertEquals(GatewayHeartbeat.Action.SEND_PING, h.poll(30_000))
    }

    @Test
    fun heartbeatDeadAfterFortyFiveSecondsOfSilence() {
        val h = GatewayHeartbeat()
        h.reset(0)
        assertEquals(GatewayHeartbeat.Action.SEND_PING, h.poll(15_000))
        assertEquals(GatewayHeartbeat.Action.SEND_PING, h.poll(30_000))
        assertEquals(GatewayHeartbeat.Action.DEAD, h.poll(45_000))
    }

    @Test
    fun anyReceivedFrameKeepsConnectionAlive() {
        val h = GatewayHeartbeat()
        h.reset(0)
        h.onReceived(40_000)
        assertEquals(GatewayHeartbeat.Action.SEND_PING, h.poll(50_000))
        assertEquals(GatewayHeartbeat.Action.NONE, h.poll(60_000))
        assertEquals(GatewayHeartbeat.Action.DEAD, h.poll(85_000))
    }
}
