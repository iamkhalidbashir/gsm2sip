package com.callagent.gateway.rtp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RtpSilenceKeepaliveTest {
    @Test
    fun pcmaSilenceUsesAlawSilenceCode() {
        // Given: the negotiated PCMA payload type.
        // When: a 20 ms silence payload is created.
        val payload = RtpSilencePayload.create(RtpPacket.PT_PCMA)

        // Then: all 160 samples use the A-law silence code.
        assertEquals(160, payload.size)
        assertTrue(payload.all { it == 0xD5.toByte() })
    }

    @Test
    fun g722SilenceUsesZeroPayload() {
        // Given: the negotiated G.722 payload type.
        // When: a 20 ms silence payload is created.
        val payload = RtpSilencePayload.create(RtpPacket.PT_G722)

        // Then: the payload remains near-silence zeros.
        assertEquals(160, payload.size)
        assertTrue(payload.all { it == 0.toByte() })
    }

    @Test
    fun endedDirectCaptureKeepsNatAliveWhileSessionRuns() {
        // Given: direct capture ended while the RTP session is still active.
        // When: the exit action is selected.
        val action = DirectCaptureExitAction.select(sessionRunning = true)

        // Then: silence RTP keeps the symmetric route and media session alive.
        assertSame(DirectCaptureExitAction.KeepNatAlive, action)
    }

    @Test
    fun endedSessionDoesNotStartKeepalive() {
        // Given: direct capture ended after the RTP session stopped.
        // When: the exit action is selected.
        val action = DirectCaptureExitAction.select(sessionRunning = false)

        // Then: no fallback sender is started.
        assertSame(DirectCaptureExitAction.Stop, action)
    }
}
