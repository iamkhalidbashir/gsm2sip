package com.callagent.gateway.gsm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallAudioSetupPolicyTest {
    @Test
    fun normalPolicyRetainsExistingSetupActions() {
        // Given: the normal production call-audio policy.
        val actions = CallAudioSetupPolicy.Normal.actions

        // When: its setup contract is inspected.
        // Then: all existing mixer, route, and volume behavior remains enabled.
        assertTrue(actions.runPreCallMixer)
        assertTrue(actions.captureMixerSnapshot)
        assertTrue(actions.runMixerDiscovery)
        assertTrue(actions.forceSpeakerRoute)
        assertTrue(actions.runActiveMixer)
        assertTrue(actions.runIncallMusicMixer)
        assertTrue(actions.setVoiceStreamVolume)
        assertFalse(actions.setMusicToMaximum)
        assertFalse(actions.runDelayedPhysicalMicIsolation)
        assertFalse(actions.runLocalReceiverIsolation)
    }

    @Test
    fun wave2PolicySkipsOnlyTargetedSetupActions() {
        // Given: the probe-like Wave 2 call-audio policy.
        val actions = CallAudioSetupPolicy.Wave2ProbeLike.actions

        // When: its setup contract is inspected.
        // Then: explicit mixer, speaker, and voice-volume changes are disabled.
        assertFalse(actions.runPreCallMixer)
        assertFalse(actions.captureMixerSnapshot)
        assertFalse(actions.runMixerDiscovery)
        assertFalse(actions.forceSpeakerRoute)
        assertFalse(actions.runActiveMixer)
        assertFalse(actions.runIncallMusicMixer)
        assertFalse(actions.setVoiceStreamVolume)
        assertTrue(actions.setMusicToMaximum)
        assertFalse(actions.runDelayedCaptureTap)
        assertFalse(actions.runDelayedPhysicalMicIsolation)
        assertFalse(actions.runLocalReceiverIsolation)
    }

    @Test
    fun wave2PolicyRetainsHalCaptureAndTeardown() {
        // Given: the probe-like Wave 2 call-audio policy.
        val actions = CallAudioSetupPolicy.Wave2ProbeLike.actions

        // When: retained lifecycle behavior is inspected.
        // Then: HAL toggles, capture, AudioTrack, and teardown remain unchanged.
        assertTrue(actions.retainHalToggle)
        assertTrue(actions.retainCapture)
        assertTrue(actions.retainAudioTrack)
        assertTrue(actions.retainTeardown)
    }

    @Test
    fun sipWave2PolicyAddsOnlyDelayedCaptureTap() {
        val actions = CallAudioSetupPolicy.Wave2SipCapture().actions

        assertFalse(actions.runPreCallMixer)
        assertFalse(actions.captureMixerSnapshot)
        assertFalse(actions.runMixerDiscovery)
        assertFalse(actions.forceSpeakerRoute)
        assertFalse(actions.runActiveMixer)
        assertFalse(actions.runIncallMusicMixer)
        assertFalse(actions.setVoiceStreamVolume)
        assertTrue(actions.setMusicToMaximum)
        assertTrue(actions.runDelayedCaptureTap)
        assertFalse(actions.runDelayedPhysicalMicIsolation)
        assertFalse(actions.runLocalReceiverIsolation)
    }

    @Test
    fun sipWave2PolicyPreservesCurrentActionValues() {
        val actions = CallAudioSetupPolicy.Wave2SipCapture().actions

        assertFalse(actions.runPreCallMixer)
        assertFalse(actions.captureMixerSnapshot)
        assertFalse(actions.runMixerDiscovery)
        assertFalse(actions.forceSpeakerRoute)
        assertFalse(actions.runActiveMixer)
        assertFalse(actions.runIncallMusicMixer)
        assertFalse(actions.setVoiceStreamVolume)
        assertTrue(actions.setMusicToMaximum)
        assertTrue(actions.runDelayedCaptureTap)
        assertTrue(actions.retainHalToggle)
        assertTrue(actions.retainCapture)
        assertTrue(actions.retainAudioTrack)
        assertTrue(actions.retainTeardown)
        assertFalse(actions.runDelayedPhysicalMicIsolation)
        assertFalse(actions.runLocalReceiverIsolation)
    }

    @Test
    fun receiverIsolationKeepsWave2MusicMaximumAndMicIsolationDisabled() {
        // Given: the receiver-only Wave2 diagnostic build configuration.
        val actions = CallAudioSetupPolicy.Wave2SipCapture(
            physicalMicIsolationEnabled = false,
            localReceiverIsolationEnabled = true,
        ).actions

        // When: its audio setup contract is inspected.
        // Then: only receiver volume isolation is enabled while Wave2 music remains maximum.
        assertTrue(actions.setMusicToMaximum)
        assertFalse(actions.runDelayedPhysicalMicIsolation)
        assertTrue(actions.runLocalReceiverIsolation)
    }

}
