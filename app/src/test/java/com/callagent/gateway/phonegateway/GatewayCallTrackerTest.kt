package com.callagent.gateway.phonegateway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayCallTrackerTest {
    private val media = MediaUrl("456", "c-1", "wss://x/y", MediaAudio("pcm16", 8000, 20))

    private fun tracker() = GatewayCallTracker(bootMs = 0)

    @Test
    fun inboundIsSentThenMediaUrlLearnsRunIdAndStopsTimer() {
        val t = tracker()
        assertEquals(
            listOf(TrackerEffect.Send(IncomingCall("c-1", "sim1", "+1", null))),
            t.onIncomingCall("c-1", "sim1", "+1", null, nowMs = 0),
        )
        assertEquals(8_000L, t.nextDeadlineMs())

        assertEquals(listOf<TrackerEffect>(TrackerEffect.StartMedia("c-1", media)), t.onMediaUrl(media))

        assertNull(t.nextDeadlineMs())
        assertTrue(t.tick(60_000).isEmpty())
        assertEquals(listOf(ActiveCall("c-1", "456")), t.activeCalls())
    }

    @Test
    fun inboundTimeoutRejectsAndReportsFailedWithOnlyCallId() {
        val t = tracker()
        t.onIncomingCall("c-1", "sim1", "+1", null, nowMs = 1_000)

        assertTrue(t.tick(8_999).isEmpty())
        val effects = t.tick(9_000)

        assertEquals(
            listOf(
                TrackerEffect.RejectGsmCall("c-1"),
                TrackerEffect.Send(CallState("c-1", GatewayCallState.FAILED, null, "timeout")),
            ),
            effects,
        )
        assertEquals(0, t.size())
        assertTrue(t.tick(20_000).isEmpty())
    }

    @Test
    fun mediaUrlAfterTimeoutIsIgnored() {
        val t = tracker()
        t.onIncomingCall("c-1", "sim1", "+1", null, nowMs = 0)
        t.tick(8_000)
        assertTrue(t.onMediaUrl(media).isEmpty())
    }

    @Test
    fun rejectIncomingRejectsGsmAndForgetsCall() {
        val t = tracker()
        t.onIncomingCall("c-1", "sim1", "+1", null, nowMs = 0)
        assertEquals(listOf<TrackerEffect>(TrackerEffect.RejectGsmCall("c-1")), t.onRejectIncoming(RejectIncoming("c-1", "busy")))
        assertEquals(0, t.size())
    }

    @Test
    fun callerHangingUpWhileRingingReportsEndedWithOnlyCallId() {
        val t = tracker()
        t.onIncomingCall("c-1", "sim1", "+1", null, nowMs = 0)
        val effects = t.onCallState("c-1", GatewayCallState.ENDED)
        assertEquals(listOf<TrackerEffect>(TrackerEffect.Send(CallState("c-1", GatewayCallState.ENDED, null, null))), effects)
        assertEquals(0, t.size())
        assertNull(t.nextDeadlineMs())
    }

    @Test
    fun outboundDialAckThenStatesCarryRunId() {
        val t = tracker()
        assertEquals(
            listOf<TrackerEffect>(TrackerEffect.StartDial("456", "sim1", "+1")),
            t.onDial(Dial("456", "sim1", "+1"), nowMs = 0),
        )
        val ack = t.acceptDial("456", "c-9")
        assertEquals(listOf<TrackerEffect>(TrackerEffect.Send(DialAck("456", "c-9"))), ack)
        assertNull(t.nextDeadlineMs())

        assertEquals(
            listOf<TrackerEffect>(TrackerEffect.Send(CallState("c-9", GatewayCallState.RINGING, "456", null))),
            t.onCallState("c-9", GatewayCallState.RINGING),
        )
        assertEquals(listOf(ActiveCall("c-9", "456")), t.activeCalls())

        val m = MediaUrl("456", "c-9", "wss://x", MediaAudio("ulaw", 8000, 20))
        assertEquals(listOf<TrackerEffect>(TrackerEffect.StartMedia("c-9", m)), t.onMediaUrl(m))
        t.onCallState("c-9", GatewayCallState.ENDED)
        assertTrue(t.activeCalls().isEmpty())
    }

    @Test
    fun dialRejectEmitsMessageAndForgetsRun() {
        val t = tracker()
        t.onDial(Dial("456", "sim1", "+1"), 0)
        assertEquals(
            listOf<TrackerEffect>(TrackerEffect.Send(DialReject("456", "busy"))),
            t.rejectDial("456", "busy"),
        )
        assertEquals(0, t.size())
        assertTrue(t.rejectDial("456", "busy").isEmpty())
    }

    @Test
    fun dialAckDeadlineAutoRejectsNotReady() {
        val t = GatewayCallTracker(dialAckDeadlineMs = 5_000, bootMs = 0)
        t.onDial(Dial("456", "sim1", "+1"), nowMs = 100)
        assertEquals(5_100L, t.nextDeadlineMs())
        assertTrue(t.tick(5_099).isEmpty())
        assertEquals(
            listOf(TrackerEffect.Send(DialReject("456", "not_ready")), TrackerEffect.DialTimedOut("456")),
            t.tick(5_100),
        )
        assertTrue(t.acceptDial("456", "c-9").isEmpty())
    }

    @Test
    fun duplicateDialIsIgnored() {
        val t = tracker()
        t.onDial(Dial("456", "sim1", "+1"), 0)
        assertTrue(t.onDial(Dial("456", "sim1", "+1"), 10).isEmpty())
        t.acceptDial("456", "c-9")
        assertTrue(t.onDial(Dial("456", "sim1", "+1"), 20).isEmpty())
    }

    @Test
    fun hangupForKnownCallEndsItButKeepsTrackingUntilTerminalState() {
        val t = tracker()
        t.onDial(Dial("456", "sim1", "+1"), 0)
        t.acceptDial("456", "c-9")
        assertEquals(
            listOf<TrackerEffect>(TrackerEffect.EndCall("c-9", "server_hangup")),
            t.onHangup(Hangup("456", "c-9")),
        )
        assertEquals(1, t.size())
        // The adapter then reports ended, still with the run_id.
        assertEquals(
            listOf<TrackerEffect>(TrackerEffect.Send(CallState("c-9", GatewayCallState.ENDED, "456", null))),
            t.onCallState("c-9", GatewayCallState.ENDED),
        )
        assertEquals(0, t.size())
    }

    @Test
    fun hangupResolvesByRunIdOnly() {
        val t = tracker()
        t.onDial(Dial("456", "sim1", "+1"), 0)
        t.acceptDial("456", "c-9")
        assertEquals(
            listOf<TrackerEffect>(TrackerEffect.EndCall("c-9", "server_hangup")),
            t.onHangup(Hangup("456", null)),
        )
    }

    @Test
    fun lateHangupAfterDialAckTimeoutStillEndsTheGsmCall() {
        val t = tracker()
        t.onDial(Dial("456", "sim1", "+1"), 0)
        t.tick(10_000) // dial_ack deadline passed, run forgotten
        // Server replies to the late dial_ack with hangup(run_id, call_id).
        assertEquals(
            listOf<TrackerEffect>(TrackerEffect.EndCall("c-9", "server_hangup_unknown")),
            t.onHangup(Hangup("456", "c-9")),
        )
    }

    @Test
    fun hangupForPendingUnackedDialAbortsIt() {
        val t = tracker()
        t.onDial(Dial("456", "sim1", "+1"), 0)
        assertEquals(listOf<TrackerEffect>(TrackerEffect.AbortDial("456")), t.onHangup(Hangup("456", null)))
        assertEquals(0, t.size())
        assertTrue(t.acceptDial("456", "c-9").isEmpty())
    }

    @Test
    fun hangupForUnknownRunWithoutCallIdDoesNothing() {
        assertTrue(tracker().onHangup(Hangup("999", null)).isEmpty())
    }

    @Test
    fun activeCallsOnlyListsCallsWithRunId() {
        val t = tracker()
        t.onIncomingCall("c-1", "sim1", "+1", null, 0) // run unknown yet
        t.onDial(Dial("7", "sim1", "+2"), 0) // not acked yet
        t.onDial(Dial("8", "sim1", "+3"), 0)
        t.acceptDial("8", "c-2")
        assertEquals(listOf(ActiveCall("c-2", "8")), t.activeCalls())
    }

    @Test
    fun newCallIdsAreUnique() {
        val t = tracker()
        assertNotEquals(t.newCallId(), t.newCallId())
    }
}
