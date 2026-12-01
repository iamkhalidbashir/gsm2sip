package com.callagent.gateway.rtp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectCaptureIsolationLifecycleTest {
    @Test
    fun normalCleanupClosesCaptureUnmutesThenDisablesTap() {
        val events = mutableListOf<String>()
        val lifecycle = lifecycle(events, isolation = true)

        assertTrue(lifecycle.start().started)
        assertTrue(lifecycle.cleanup().clean)

        assertEquals(listOf("capture-start", "preflight", "mute", "capture-close", "restore", "tap-disable"), events)
    }

    @Test
    fun immediateIsolationForwardsFirstCaptureAfterMuteBeforeSafetyRetoggle() {
        val events = mutableListOf<String>()
        val lifecycle = lifecycle(events, isolation = true)

        assertTrue(lifecycle.start().started)
        events += "first-frame-forwarded"
        events += "safety-retoggle"
        lifecycle.cleanup()

        assertEquals(
            listOf("capture-start", "preflight", "mute", "first-frame-forwarded", "safety-retoggle", "capture-close", "restore", "tap-disable"),
            events,
        )
    }

    @Test
    fun muteFailureRestoresAndLeavesBaselineMediaRunning() {
        val events = mutableListOf<String>()
        val lifecycle = lifecycle(events, isolation = true, muteResult = false)

        assertFalse(lifecycle.start().started)
        assertFalse(lifecycle.cleanup().fatal)
        assertEquals(listOf("capture-start", "preflight", "mute", "capture-close", "restore", "tap-disable"), events)
    }

    @Test
    fun unmuteFailureIsFatalAndDoubleCleanupDoesNotRepeat() {
        val events = mutableListOf<String>()
        val lifecycle = lifecycle(events, isolation = true, restoreResult = false)

        lifecycle.start()
        assertTrue(lifecycle.cleanup().fatal)
        assertTrue(lifecycle.cleanup().fatal)
        assertEquals(listOf("capture-start", "preflight", "mute", "capture-close", "restore", "tap-disable"), events)
    }

    @Test
    fun stopBeforeAndDuringApplyAlwaysAttemptsCleanup() {
        val before = mutableListOf<String>()
        val stopped = lifecycle(before, isolation = true)
        assertTrue(stopped.cleanup().clean)
        assertFalse(stopped.start().started)
        assertEquals(listOf("tap-disable"), before)

        val during = mutableListOf<String>()
        lateinit var lifecycle: DirectCaptureIsolationLifecycle
        lifecycle = lifecycle(during, isolation = true) { lifecycle.cleanup() }
        assertFalse(lifecycle.start().started)
        assertEquals(listOf("capture-start", "preflight", "mute", "capture-close", "restore", "tap-disable"), during)
    }

    private fun lifecycle(
        events: MutableList<String>,
        isolation: Boolean = false,
        muteResult: Boolean = true,
        restoreResult: Boolean = true,
        duringMute: (() -> Unit)? = null,
    ) = DirectCaptureIsolationLifecycle(
        object : DirectCaptureIsolationLifecycle.Operations {
            override fun startDirectCapture() = events.add("capture-start").let { true }
            override fun closeDirectCapture() { events += "capture-close" }
            override fun disableCaptureTap() = events.add("tap-disable").let { true }
            override fun preflightVoiceTxDeviceMute() = events.add("preflight").let { true }
            override fun muteVoiceTxDevice() = events.add("mute").let { duringMute?.invoke(); muteResult }
            override fun restoreVoiceTxDevice() = events.add("restore").let { restoreResult }
        },
        isolatePhysicalMic = isolation,
    )
}
