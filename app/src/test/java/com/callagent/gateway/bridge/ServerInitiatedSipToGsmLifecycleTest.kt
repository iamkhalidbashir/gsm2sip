package com.callagent.gateway.bridge

import com.callagent.gateway.gsm.CallAudioSetupPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerInitiatedSipToGsmLifecycleTest {
    @Test
    fun gsmActiveCompletesPendingSipCallOnceWithCapturedWave2Policy() {
        val lifecycle = ServerInitiatedSipToGsmLifecycle<Any>()
        val sipCall = Any()
        val policy = CallAudioSetupPolicy.Wave2SipCapture()
        lifecycle.begin(sipCall, policy)

        val firstActive = lifecycle.takeForGsmActive()
        val duplicateActive = lifecycle.takeForGsmActive()

        assertSame(sipCall, firstActive?.call)
        assertSame(policy, firstActive?.audioSetupPolicy)
        assertNull(duplicateActive)
    }

    @Test
    fun reregistrationDoesNotDiscardPendingCallBeforeGsmActive() {
        val lifecycle = ServerInitiatedSipToGsmLifecycle<Any>()
        val sipCall = Any()
        lifecycle.begin(sipCall, CallAudioSetupPolicy.Wave2SipCapture())

        val publishesIdle = CallOrchestrator.shouldPublishRegistrationReadiness(
            CallOrchestrator.BridgeState.GSM_DIALING,
        )
        val pending = lifecycle.takeForGsmActive()

        assertFalse(publishesIdle)
        assertSame(sipCall, pending?.call)
    }

    @Test
    fun cancellationClearsPendingCallSoLaterGsmActiveCannotAnswerIt() {
        val lifecycle = ServerInitiatedSipToGsmLifecycle<Any>()
        val sipCall = Any()
        lifecycle.begin(sipCall, CallAudioSetupPolicy.Wave2SipCapture())

        assertTrue(lifecycle.cancel(sipCall))
        assertNull(lifecycle.takeForGsmActive())
    }

    @Test
    fun cancellationAfterGsmActiveBeforeBridgeWorkerResumesPreventsAcceptAndRtp() {
        val lifecycle = ServerInitiatedSipToGsmLifecycle<String>()
        lifecycle.begin("invite", CallAudioSetupPolicy.Wave2SipCapture())
        val handoff = requireNotNull(lifecycle.takeForGsmActive())
        val events = mutableListOf<String>()

        assertTrue(lifecycle.cancel("invite"))
        assertFalse(lifecycle.runIfCurrent(handoff) { events += "accept" })
        assertFalse(lifecycle.isCurrent(handoff))

        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun currentHandoffStartsAcceptAndRtpExactlyOnceWithCapturedPolicy() {
        val lifecycle = ServerInitiatedSipToGsmLifecycle<String>()
        val policy = CallAudioSetupPolicy.Wave2SipCapture(physicalMicIsolationEnabled = true)
        lifecycle.begin("invite", policy)
        val handoff = requireNotNull(lifecycle.takeForGsmActive())
        val events = mutableListOf<String>()

        assertTrue(lifecycle.runIfCurrent(handoff) { events += "accept" })
        assertTrue(lifecycle.isCurrent(handoff))
        events += "rtp"
        assertEquals(policy, handoff.audioSetupPolicy)
        assertEquals(listOf("accept", "rtp"), events)
    }

    @Test
    fun cancellationAfterAcceptInvalidatesRtpStartupAndIsIdempotent() {
        val lifecycle = ServerInitiatedSipToGsmLifecycle<String>()
        lifecycle.begin("invite", CallAudioSetupPolicy.Wave2SipCapture())
        val handoff = requireNotNull(lifecycle.takeForGsmActive())
        val events = mutableListOf<String>()

        assertTrue(lifecycle.runIfCurrent(handoff) { events += "accept" })
        assertTrue(lifecycle.cancel("invite"))
        assertFalse(lifecycle.isCurrent(handoff))
        assertFalse(lifecycle.cancel("invite"))
        assertEquals(listOf("accept"), events)
    }

    @Test
    fun cancelBeforeActiveForceResetAndStaleGenerationInvalidateWorkers() {
        val lifecycle = ServerInitiatedSipToGsmLifecycle<String>()
        lifecycle.begin("first", CallAudioSetupPolicy.Wave2SipCapture())
        assertTrue(lifecycle.cancel("first"))
        assertNull(lifecycle.takeForGsmActive())

        lifecycle.begin("second", CallAudioSetupPolicy.Wave2SipCapture())
        val stale = requireNotNull(lifecycle.takeForGsmActive())
        lifecycle.clear()
        lifecycle.begin("third", CallAudioSetupPolicy.Wave2SipCapture())
        val current = requireNotNull(lifecycle.takeForGsmActive())
        assertFalse(lifecycle.runIfCurrent(stale) { error("stale worker ran") })
        assertTrue(lifecycle.runIfCurrent(current) {})
    }
}
