package com.callagent.gateway.rtp

import com.callagent.gateway.PcmEndpoint
import com.callagent.gateway.QualcommMultiMedia9Profile
import com.callagent.gateway.gsm.CallAudioSetupPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureTapPlanTest {
    @Test
    fun wave2SelectsOnlyDelayedVocRecDlTap() {
        val profile = QualcommMultiMedia9Profile.create(PcmEndpoint(card = 0, device = 23))

        val plan = CaptureTapPlan.select(CallAudioSetupPolicy.Wave2SipCapture.actions, profile)

        assertNotNull(plan)
        requireNotNull(plan)
        assertEquals(3_500L, plan.settleDelayMs)
        assertEquals("tinymix 'MultiMedia9 Mixer VOC_REC_DL' 1 0 2>/dev/null", plan.enableCmd)
        assertEquals("tinymix 'MultiMedia9 Mixer VOC_REC_DL' 2>/dev/null", plan.readbackCmd)
        assertEquals("tinymix 'MultiMedia9 Mixer VOC_REC_DL' 0 0 2>/dev/null", plan.disableCmd)
        val commands = listOf(plan.enableCmd, plan.readbackCmd, plan.disableCmd).joinToString(";")
        assertFalse(commands.contains("PROXY_TX"))
        assertFalse(commands.contains("SPK Active"))
        assertFalse(commands.contains("Incall_Music"))
        assertFalse(commands.contains("ADC1_MIXER"))
    }

    @Test
    fun normalPolicyDoesNotAddDelayedCaptureTap() {
        val profile = QualcommMultiMedia9Profile.create(PcmEndpoint(card = 0, device = 23))

        val plan = CaptureTapPlan.select(CallAudioSetupPolicy.Normal.actions, profile)

        assertNull(plan)
    }

    @Test
    fun captureTapReadbackRequiresSuccessfulEnabledFirstChannel() {
        assertTrue(CaptureTapReadback.isEnabled("ENABLE_EXIT=0\nMultiMedia9 Mixer VOC_REC_DL: On Off\nREADBACK_EXIT=0"))
        assertTrue(CaptureTapReadback.isEnabled("ENABLE_EXIT=0\n1 0\nREADBACK_EXIT=0"))
        assertTrue(CaptureTapReadback.isEnabled("ENABLE_EXIT=0\ninfo\nMultiMedia9 Mixer VOC_REC_DL: On Off\nREADBACK_EXIT=0"))
        assertFalse(CaptureTapReadback.isEnabled("ENABLE_EXIT=1\nMultiMedia9 Mixer VOC_REC_DL: On Off\nREADBACK_EXIT=0"))
        assertFalse(CaptureTapReadback.isEnabled("ENABLE_EXIT=0\nMultiMedia9 Mixer VOC_REC_DL: On Off\nREADBACK_EXIT=1"))
        assertFalse(CaptureTapReadback.isEnabled("ENABLE_EXIT=0\nMultiMedia9 Mixer VOC_REC_DL: Off Off\nREADBACK_EXIT=0"))
        assertTrue(CaptureTapReadback.isDisabled("DISABLE_EXIT=0\nMultiMedia9 Mixer VOC_REC_DL: Off Off\nREADBACK_EXIT=0"))
        assertFalse(CaptureTapReadback.isDisabled("DISABLE_EXIT=0\nMultiMedia9 Mixer VOC_REC_DL: On Off\nREADBACK_EXIT=0"))
        assertFalse(CaptureTapReadback.isDisabled("DISABLE_EXIT=1\nMultiMedia9 Mixer VOC_REC_DL: Off Off\nREADBACK_EXIT=0"))
    }
}
