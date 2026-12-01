package com.callagent.gateway.rtp

import com.callagent.gateway.PcmEndpoint
import com.callagent.gateway.QualcommMultiMedia9Profile
import com.callagent.gateway.gsm.CallAudioSetupPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureTapPlanTest {
    @Test
    fun wave2MicIsolationRestoresAcceptedMonoVocRecDownlinkTap() {
        val plan = requireNotNull(
            CaptureTapPlan.select(
                CallAudioSetupPolicy.Wave2SipCapture(physicalMicIsolationEnabled = true).actions,
                QualcommMultiMedia9Profile.create(PcmEndpoint(card = 0, device = 23)),
            ),
        )

        assertEquals(listOf("MultiMedia9 Mixer VOC_REC_DL"), plan.controls)
        assertEquals(0L, plan.settleDelayMs)
        assertFalse(plan.waitForSafetyRetoggle)
        assertEquals("tinymix 'MultiMedia9 Mixer VOC_REC_DL' 1 0 2>/dev/null", plan.enableCmd)
        assertEquals(listOf("tinymix 'MultiMedia9 Mixer VOC_REC_DL' 0 0 2>/dev/null"), plan.disableCmds)
        assertFalse(listOf(plan.enableCmd, plan.readbackCmd).plus(plan.disableCmds).joinToString(";").contains("VOC_REC_UL"))
    }

    @Test
    fun normalPolicyDoesNotAddDelayedCaptureTap() {
        assertNull(CaptureTapPlan.select(CallAudioSetupPolicy.Normal.actions, QualcommMultiMedia9Profile.create(PcmEndpoint(0, 23))))
    }

    @Test
    fun monoTapReadbackVerifiesEnableAndDisable() {
        val plan = requireNotNull(CaptureTapPlan.select(CallAudioSetupPolicy.Wave2SipCapture().actions, QualcommMultiMedia9Profile.create(PcmEndpoint(0, 23))))
        val enabled = "ENABLE_EXIT=0\nMultiMedia9 Mixer VOC_REC_DL: On Off\nREADBACK_EXIT=0"
        assertTrue(CaptureTapReadback.isEnabled(enabled, plan))
        assertTrue(CaptureTapReadback.isControlDisabled(enabled.replace("ENABLE", "DISABLE").replace("On Off", "Off Off"), plan, plan.controls.single()))
    }

    @Test
    fun nonIsolationWave2RetainsDelayedSafetyRetoggleTiming() {
        val plan = requireNotNull(
            CaptureTapPlan.select(
                CallAudioSetupPolicy.Wave2SipCapture(physicalMicIsolationEnabled = false).actions,
                QualcommMultiMedia9Profile.create(PcmEndpoint(0, 23)),
            ),
        )

        assertEquals(3_500L, plan.settleDelayMs)
        assertTrue(plan.waitForSafetyRetoggle)
    }
}
