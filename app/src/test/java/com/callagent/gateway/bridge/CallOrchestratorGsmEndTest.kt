package com.callagent.gateway.bridge

import android.telecom.DisconnectCause
import com.callagent.gateway.bridge.CallControlTransport.CallState
import org.junit.Assert.assertEquals
import org.junit.Test

class CallOrchestratorGsmEndTest {
    private fun classify(code: Int?, wasActive: Boolean, backendInitiated: Boolean) =
        CallOrchestrator.classifyGsmEnd(code, wasActive, backendInitiated)

    @Test
    fun inboundCallerHangingUpWhileRingingIsEnded() {
        // Given: an inbound GSM call that never became active and the caller gave up.
        assertEquals(CallState.ENDED, classify(DisconnectCause.MISSED, false, false))
        assertEquals(CallState.ENDED, classify(DisconnectCause.REMOTE, false, false))
    }

    @Test
    fun answeredCallIsAlwaysEnded() {
        assertEquals(CallState.ENDED, classify(DisconnectCause.BUSY, true, true))
        assertEquals(CallState.ENDED, classify(DisconnectCause.ERROR, true, true))
    }

    @Test
    fun unansweredOutboundDialsMapBusyNoAnswerAndFailed() {
        assertEquals(CallState.BUSY, classify(DisconnectCause.BUSY, false, true))
        assertEquals(CallState.NO_ANSWER, classify(DisconnectCause.REMOTE, false, true))
        assertEquals(CallState.NO_ANSWER, classify(DisconnectCause.MISSED, false, true))
        assertEquals(CallState.NO_ANSWER, classify(DisconnectCause.CANCELED, false, true))
        assertEquals(CallState.NO_ANSWER, classify(DisconnectCause.REJECTED, false, true))
        assertEquals(CallState.FAILED, classify(DisconnectCause.ERROR, false, true))
    }

    @Test
    fun missingCauseIsEnded() {
        assertEquals(CallState.ENDED, classify(null, false, true))
    }
}
