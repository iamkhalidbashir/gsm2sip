package com.callagent.gateway.bridge

import com.callagent.gateway.rtp.PlaybackContentSource
import com.callagent.gateway.rtp.RtpPacket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class DiallerActiveRtpPlanTest {
    @Test
    fun explicitWave1DiallerStartsLoopbackTone() {
        // Given: an explicitly enabled Wave 1 dialler call.
        val source = PlaybackContentSource.Wave1LocalTone

        // When: the active-call orchestration plan is selected.
        val plan = DiallerActiveRtpPlan.select(diallerInitiated = true, source)

        // Then: SIP is bypassed for the loopback tone session.
        assertSame(DiallerActiveRtpPlan.StartWave1LoopbackTone, plan)
    }

    @Test
    fun normalDiallerKeepsSipBridge() {
        // Given: a normal RTP-decoded dialler call.
        val source = PlaybackContentSource.RtpDecoded

        // When: the active-call orchestration plan is selected.
        val plan = DiallerActiveRtpPlan.select(diallerInitiated = true, source)

        // Then: the existing SIP bridge remains selected.
        assertSame(DiallerActiveRtpPlan.StartNormalSipBridge, plan)
    }

    @Test
    fun nonDiallerWave1DoesNotBypassSip() {
        // Given: Wave 1 content outside the dialler-initiated flow.
        val source = PlaybackContentSource.Wave1LocalTone

        // When: the active-call orchestration plan is selected.
        val plan = DiallerActiveRtpPlan.select(diallerInitiated = false, source)

        // Then: other call flows retain their existing SIP behavior.
        assertSame(DiallerActiveRtpPlan.StartNormalSipBridge, plan)
    }

    @Test
    fun wave1EndpointIsLocalDiscardPcma() {
        // Given: the Wave 1 loopback endpoint.
        val endpoint = Wave1LoopbackRtpEndpoint

        // When: its immutable transport values are inspected.
        // Then: no packet can leave the phone or depend on Asterisk.
        assertEquals("127.0.0.1", endpoint.remoteAddress)
        assertEquals(9, endpoint.remotePort)
        assertEquals(RtpPacket.PT_PCMA, endpoint.payloadType)
    }
}
