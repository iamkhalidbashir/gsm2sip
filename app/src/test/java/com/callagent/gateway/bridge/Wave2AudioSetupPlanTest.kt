package com.callagent.gateway.bridge

import com.callagent.gateway.gsm.CallAudioSetupPolicy
import com.callagent.gateway.rtp.PlaybackContentSource
import org.junit.Assert.assertSame
import org.junit.Test

class Wave2AudioSetupPlanTest {
    @Test
    fun explicitWave1LoopbackSelectsProbeLikePolicy() {
        // Given: the explicit debug-tone dialler plan.
        val diallerPlan = DiallerActiveRtpPlan.StartWave1LoopbackTone

        // When: the active-call audio policy is selected.
        val policy = Wave2AudioSetupPlan.select(diallerPlan)

        // Then: setup matches the frozen probe rather than normal mixer orchestration.
        assertSame(CallAudioSetupPolicy.Wave2ProbeLike, policy)
    }

    @Test
    fun normalDiallerSelectsNormalPolicy() {
        // Given: the normal SIP bridge plan.
        val diallerPlan = DiallerActiveRtpPlan.StartNormalSipBridge

        // When: the active-call audio policy is selected.
        val policy = Wave2AudioSetupPlan.select(diallerPlan)

        // Then: existing production audio setup remains unchanged.
        assertSame(CallAudioSetupPolicy.Normal, policy)
    }

    @Test
    fun releaseRequestedWave1StillSelectsNormalPolicy() {
        // Given: a release build where Wave 1 was externally requested.
        val source = PlaybackContentSource.select(isDebug = false, wave1Enabled = true)
        val diallerPlan = DiallerActiveRtpPlan.select(diallerInitiated = true, source)

        // When: the chained audio policy is selected.
        val policy = Wave2AudioSetupPlan.select(diallerPlan)

        // Then: release remains on the normal production path.
        assertSame(CallAudioSetupPolicy.Normal, policy)
    }

    @Test
    fun defaultDebugStillSelectsNormalPolicy() {
        // Given: an ordinary debug build with Wave 1 disabled.
        val source = PlaybackContentSource.select(isDebug = true, wave1Enabled = false)
        val diallerPlan = DiallerActiveRtpPlan.select(diallerInitiated = true, source)

        // When: the chained audio policy is selected.
        val policy = Wave2AudioSetupPlan.select(diallerPlan)

        // Then: debug defaults remain on the normal production path.
        assertSame(CallAudioSetupPolicy.Normal, policy)
    }
}
