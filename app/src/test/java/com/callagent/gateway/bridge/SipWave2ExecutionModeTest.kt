package com.callagent.gateway.bridge

import com.callagent.gateway.gsm.CallAudioSetupPolicy
import com.callagent.gateway.rtp.PlaybackContentSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SipWave2ExecutionModeTest {
    @Test
    fun defaultDebugUsesNormalSipAndAudioPolicy() {
        // Given: an ordinary debug dialler call.
        val mode = DiallerExecutionMode.select(
            isDebug = true,
            wave1LocalToneEnabled = false,
            wave2SipAudioEnabled = false,
            diallerInitiated = true,
        )

        // When: the execution mode is resolved.
        // Then: existing decoded SIP behavior remains unchanged.
        assertSame(PlaybackContentSource.RtpDecoded, mode.playbackContentSource)
        assertSame(DiallerActiveRtpPlan.StartNormalSipBridge, mode.diallerPlan)
        assertSame(CallAudioSetupPolicy.Normal, mode.audioSetupPolicy)
    }

    @Test
    fun releaseIgnoresRequestedDiagnosticModes() {
        // Given: externally requested diagnostic flags on a release call.
        val mode = DiallerExecutionMode.select(
            isDebug = false,
            wave1LocalToneEnabled = true,
            wave2SipAudioEnabled = true,
            diallerInitiated = true,
        )

        // When: the execution mode is resolved.
        // Then: release remains decoded SIP with the normal policy.
        assertSame(PlaybackContentSource.RtpDecoded, mode.playbackContentSource)
        assertSame(DiallerActiveRtpPlan.StartNormalSipBridge, mode.diallerPlan)
        assertSame(CallAudioSetupPolicy.Normal, mode.audioSetupPolicy)
    }

    @Test
    fun wave1DiallerPreservesLoopbackToneBehavior() {
        // Given: the existing explicit local-tone debug mode.
        val mode = DiallerExecutionMode.select(
            isDebug = true,
            wave1LocalToneEnabled = true,
            wave2SipAudioEnabled = false,
            diallerInitiated = true,
        )

        // When: the execution mode is resolved.
        // Then: the frozen Wave 1 behavior remains intact.
        assertSame(PlaybackContentSource.Wave1LocalTone, mode.playbackContentSource)
        assertSame(DiallerActiveRtpPlan.StartWave1LoopbackTone, mode.diallerPlan)
        assertSame(CallAudioSetupPolicy.Wave2ProbeLike, mode.audioSetupPolicy)
    }

    @Test
    fun sipWave2DiallerUsesDecodedRtpWithProbeLikeAudio() {
        // Given: the explicit SIP-Wave2 debug mode.
        val mode = DiallerExecutionMode.select(
            isDebug = true,
            wave1LocalToneEnabled = false,
            wave2SipAudioEnabled = true,
            diallerInitiated = true,
        )

        // When: the execution mode is resolved.
        // Then: normal SIP signaling feeds decoded RTP into the proven audio policy.
        assertSame(PlaybackContentSource.RtpDecoded, mode.playbackContentSource)
        assertSame(DiallerActiveRtpPlan.StartNormalSipBridge, mode.diallerPlan)
        assertTrue(mode.audioSetupPolicy is CallAudioSetupPolicy.Wave2SipCapture)
    }

    @Test
    fun serverInitiatedSipWave2UsesSipCapturePolicy() {
        // Given: a server-initiated SIP-Wave2 build outside the dialler flow.
        val mode = DiallerExecutionMode.select(
            isDebug = true,
            wave1LocalToneEnabled = false,
            wave2SipAudioEnabled = true,
            diallerInitiated = false,
        )

        // When: the execution mode is resolved.
        // Then: server-initiated SIP-Wave2 uses decoded RTP, the normal SIP bridge, and SIP capture.
        assertSame(PlaybackContentSource.RtpDecoded, mode.playbackContentSource)
        assertSame(DiallerActiveRtpPlan.StartNormalSipBridge, mode.diallerPlan)
        assertTrue(mode.audioSetupPolicy is CallAudioSetupPolicy.Wave2SipCapture)
    }

    @Test
    fun explicitDebugSipWave2GatesRequestedIsolationCapabilities() {
        val mode = DiallerExecutionMode.select(
            isDebug = true,
            wave1LocalToneEnabled = false,
            wave2SipAudioEnabled = true,
            wave2MicIsolationEnabled = true,
            wave2ReceiverIsolationEnabled = true,
            diallerInitiated = true,
        )

        assertTrue(mode.audioSetupPolicy is CallAudioSetupPolicy.Wave2SipCapture)
        assertTrue(mode.audioSetupPolicy.actions.runDelayedPhysicalMicIsolation)
        assertTrue(mode.audioSetupPolicy.actions.runLocalReceiverIsolation)
    }

    @Test
    fun inboundGsmCallsUseTheServerInitiatedWave2MicIsolationPolicy() {
        // Given: the build-level mode CallOrchestrator also applies to inbound GSM calls.
        val mode = DiallerExecutionMode.select(
            isDebug = true,
            wave1LocalToneEnabled = false,
            wave2SipAudioEnabled = true,
            wave2MicIsolationEnabled = true,
            diallerInitiated = false,
        )

        // Then: inbound answer and RTP get the proven Wave2 capture route, not Normal.
        assertEquals(
            CallAudioSetupPolicy.Wave2SipCapture(physicalMicIsolationEnabled = true),
            mode.audioSetupPolicy,
        )
        assertFalse(mode.audioSetupPolicy.actions.runPreCallMixer)
        assertFalse(mode.audioSetupPolicy.actions.runActiveMixer)
        assertTrue(mode.audioSetupPolicy.actions.runDelayedPhysicalMicIsolation)
    }

    @Test
    fun defaultDebugWave1AndNonWave2RemainIsolationFree() {
        val defaultDebug = DiallerExecutionMode.select(
            isDebug = true,
            wave1LocalToneEnabled = false,
            wave2SipAudioEnabled = false,
            wave2MicIsolationEnabled = true,
            wave2ReceiverIsolationEnabled = true,
            diallerInitiated = true,
        )
        val wave1 = DiallerExecutionMode.select(
            isDebug = true,
            wave1LocalToneEnabled = true,
            wave2SipAudioEnabled = false,
            wave2MicIsolationEnabled = true,
            wave2ReceiverIsolationEnabled = true,
            diallerInitiated = true,
        )

        assertFalse(defaultDebug.audioSetupPolicy.actions.runDelayedPhysicalMicIsolation)
        assertFalse(defaultDebug.audioSetupPolicy.actions.runLocalReceiverIsolation)
        assertFalse(wave1.audioSetupPolicy.actions.runDelayedPhysicalMicIsolation)
        assertFalse(wave1.audioSetupPolicy.actions.runLocalReceiverIsolation)
    }

    @Test
    fun releaseForcesRequestedIsolationCapabilitiesOff() {
        val mode = DiallerExecutionMode.select(
            isDebug = false,
            wave1LocalToneEnabled = true,
            wave2SipAudioEnabled = true,
            wave2MicIsolationEnabled = true,
            wave2ReceiverIsolationEnabled = true,
            diallerInitiated = true,
        )

        assertSame(CallAudioSetupPolicy.Normal, mode.audioSetupPolicy)
        assertFalse(mode.audioSetupPolicy.actions.runDelayedPhysicalMicIsolation)
        assertFalse(mode.audioSetupPolicy.actions.runLocalReceiverIsolation)
    }

    @Test(expected = IllegalArgumentException::class)
    fun debugRejectsBothDiagnosticModes() {
        // Given: both mutually exclusive debug modes were requested.
        // When: the execution mode is resolved.
        DiallerExecutionMode.select(
            isDebug = true,
            wave1LocalToneEnabled = true,
            wave2SipAudioEnabled = true,
            diallerInitiated = true,
        )

        // Then: selection fails instead of creating an ambiguous call mode.
    }
}
