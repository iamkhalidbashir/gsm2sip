package com.callagent.gateway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceProfileSelectorTest {
    @Test
    fun selectsMultiMedia9ProfileForAnyDeviceWithRequiredMixerRoute() {
        val profile = DeviceProfileSelector.select(
            hardware = "qcom",
            board = "bengal",
            model = "sm-a736b",
            multiMedia9CaptureEndpoint = PcmEndpoint(card = 3, device = 7),
        )

        assertEquals("Qualcomm MultiMedia9 voice", profile.name)
        assertTrue(profile.synchronousMixerSetup)
        assertTrue(profile.voiceDownlinkWorks)
        assertEquals(100, profile.musicVolPercent)
        assertEquals(1, profile.captureGain)
        assertEquals(1, profile.playbackGain)
        assertEquals(50, profile.noiseGateThreshold)
        assertTrue(profile.mixerSetupCmd.contains("MultiMedia9 Mixer VOC_REC_DL"))
        assertFalse(profile.mixerSetupCmd.contains("VoiceMMode1_Tx Mixer TX_CDC_DMA_TX_3_MMode1"))
        assertTrue(profile.mixerSetupCmd.contains("PRI_MI2S_RX_Voice Mixer VoiceMMode1"))
        assertTrue(profile.mixerSetupCmd.contains("SPK Active"))
        assertFalse(profile.mixerPreCallCmd.contains("VoiceMMode1_Tx Mixer TX_CDC_DMA_TX_3_MMode1"))
        assertTrue(profile.mixerPreCallCmd.contains("PRI_MI2S_RX_Voice Mixer VoiceMMode1"))
        assertTrue(profile.mixerPreCallCmd.contains("SPK Active"))
        assertFalse(profile.mixerSetupCmd.contains("Incall_Music Audio Mixer MultiMedia9"))
        assertTrue(profile.mixerFrameworkPlaybackCmd.isEmpty())
        assertTrue(profile.preferIncallMusicUplink)
        assertTrue(profile.mixerIncallMusicCmd.contains("Incall_Music Audio Mixer MultiMedia9"))
        assertFalse(profile.mixerIncallMusicCmd.contains("VoiceMMode1_Tx Mixer TX_CDC_DMA_TX_3_MMode1"))
        assertTrue(profile.mixerIncallMusicCmd.contains("Incall_Music_2 Audio Mixer MultiMedia9"))
        assertFalse(profile.mixerIncallMusicCmd.contains("Voice Tx Mute"))
        assertTrue(profile.mixerStateControls.contains("MultiMedia9 Mixer VOC_REC_DL"))
        assertTrue(profile.mixerStateControls.contains("Incall_Music_2 Audio Mixer MultiMedia9"))
        assertTrue(profile.mixerStateControls.contains("VoiceMMode1_Tx Mixer PROXY_TX_MMode1"))
        assertTrue(profile.mixerStateControls.contains("VoiceMMode1_Tx Mixer AFE_PCM_TX_MMode1"))
        assertTrue(profile.mixerDiagGrep.contains("PROXY_TX"))
        assertTrue(profile.mixerDiagGrep.contains("AFE_PCM"))
        assertFalse(profile.mixerStateControls.contains("Voice Tx Mute"))
        assertFalse(profile.mixerSetupCmd.contains("Voice Tx Mute"))
        assertEquals(PcmCaptureConfig(card = 3, device = 7, channels = 1, rate = 8000, bits = 16), profile.directCapture)
        assertEquals(null, profile.directPlayback)
    }

    @Test
    fun preservesGenericQualcommProfileForOtherQcomModels() {
        val profile = DeviceProfileSelector.select(
            hardware = "qcom",
            board = "bengal",
            model = "sm-a135f",
            multiMedia9CaptureEndpoint = null,
        )

        assertEquals("Generic Qualcomm", profile.name)
    }
}
