package com.callagent.gateway.bridge

import org.junit.Assert.assertFalse
import org.junit.Test

class CallOrchestratorRegistrationTest {
    @Test
    fun registrationSuccessDoesNotResetPendingSipToGsmDialToIdle() {
        val publishesIdle = CallOrchestrator.shouldPublishRegistrationReadiness(
            CallOrchestrator.BridgeState.GSM_DIALING,
        )

        assertFalse(publishesIdle)
    }
}
