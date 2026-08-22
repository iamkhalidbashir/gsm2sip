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
        val actions = CallAudioSetupPolicy.Wave2SipCapture.actions

        assertFalse(actions.runPreCallMixer)
        assertFalse(actions.captureMixerSnapshot)
        assertFalse(actions.runMixerDiscovery)
        assertFalse(actions.forceSpeakerRoute)
        assertFalse(actions.runActiveMixer)
        assertFalse(actions.runIncallMusicMixer)
        assertFalse(actions.setVoiceStreamVolume)
        assertTrue(actions.setMusicToMaximum)
        assertTrue(actions.runDelayedCaptureTap)
    }
}
