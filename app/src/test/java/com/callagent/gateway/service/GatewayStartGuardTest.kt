package com.callagent.gateway.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayStartGuardTest {
    @Test
    fun secondStartDuringInitializationIsSkipped() {
        assertTrue(GatewayStartGuard.shouldSkip(stopped = false, hasClient = false, initInFlight = true))
    }

    @Test
    fun startWhileRunningIsSkipped() {
        assertTrue(GatewayStartGuard.shouldSkip(stopped = false, hasClient = true, initInFlight = false))
    }

    @Test
    fun firstStartProceeds() {
        assertFalse(GatewayStartGuard.shouldSkip(stopped = false, hasClient = false, initInFlight = false))
    }

    @Test
    fun startAfterStopProceedsEvenIfAnOldInitIsStillRunning() {
        assertFalse(GatewayStartGuard.shouldSkip(stopped = true, hasClient = false, initInFlight = true))
        assertFalse(GatewayStartGuard.shouldSkip(stopped = true, hasClient = true, initInFlight = false))
    }

    @Test
    fun staleInitWithMismatchedGenerationIsDiscarded() {
        assertTrue(GatewayStartGuard.isStale(capturedGeneration = 1, currentGeneration = 2, stopped = false))
    }

    @Test
    fun initIsStaleOnceStopped() {
        assertTrue(GatewayStartGuard.isStale(capturedGeneration = 2, currentGeneration = 2, stopped = true))
    }

    @Test
    fun currentInitIsNotStale() {
        assertFalse(GatewayStartGuard.isStale(capturedGeneration = 2, currentGeneration = 2, stopped = false))
    }
}
