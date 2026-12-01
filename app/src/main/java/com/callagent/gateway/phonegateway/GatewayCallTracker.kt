package com.callagent.gateway.phonegateway

/** What the call layer must do as a result of a tracker transition. */
sealed interface TrackerEffect {
    /** Send this message on the control socket. */
    data class Send(val message: ClientMessage) : TrackerEffect

    /** Inbound call: reject the still-ringing GSM call. */
    data class RejectGsmCall(val callId: String) : TrackerEffect

    /**
     * End the GSM call for [callId] (idempotent: no-op if the adapter has no such call).
     * The adapter reports the outcome with [GatewayCallTracker.onCallState].
     */
    data class EndCall(val callId: String, val reason: String) : TrackerEffect

    /** Inbound: answer GSM and open the media socket when audio is ready. Outbound: open media. */
    data class StartMedia(val callId: String, val media: MediaUrl) : TrackerEffect

    /** Server asked to dial; the adapter should start dialing then call [GatewayCallTracker.acceptDial]/[GatewayCallTracker.rejectDial]. */
    data class StartDial(val runId: String, val lineId: String, val number: String) : TrackerEffect

    /** The local dial_ack deadline passed; a dial_reject was already emitted. Abort anything started for [runId]. */
    data class DialTimedOut(val runId: String) : TrackerEffect

    /** The server hung up a dial still waiting for the local ack: abort any dial in progress for [runId]. */
    data class AbortDial(val runId: String) : TrackerEffect
}

/**
 * Pure per-call state for the Phone Gateway client: client call_id to run_id mapping,
 * the inbound 8 s wait for media_url/reject_incoming, the outbound dial_ack deadline,
 * late hangups and the hello `active_calls` list.
 *
 * No timers: the owner calls [tick] (use [nextDeadlineMs] to schedule it) and passes
 * monotonic millisecond timestamps (never wall-clock; [bootMs] is only for id uniqueness).  All methods are synchronized so the control
 * thread and the call threads may share one instance.
 */
class GatewayCallTracker(
    private val inboundTimeoutMs: Long = INBOUND_TIMEOUT_MS,
    // Spec: reply within 5 s.  Default leaves margin for the network hop.
    private val dialAckDeadlineMs: Long = DIAL_ACK_DEADLINE_MS,
    private val bootMs: Long = System.currentTimeMillis(),
) {
    private enum class Phase { AWAITING_MEDIA_URL, ACTIVE }

    private class Call(
        val callId: String,
        var runId: String?,
        var phase: Phase,
        var deadlineMs: Long?,
        var mediaStarted: Boolean = false,
        var hangupRequested: Boolean = false,
    )

    private class PendingDial(val runId: String, var deadlineMs: Long)

    private val calls = LinkedHashMap<String, Call>()
    private val pendingDials = LinkedHashMap<String, PendingDial>()
    private var counter = 0L

    /** New client call_id, unique per device across restarts. */
    @Synchronized
    fun newCallId(): String = "c-" + java.lang.Long.toString(bootMs, 36) + "-" + (++counter)

    // ---- inbound ----------------------------------------------------------

    /** A GSM call is ringing: register it and emit `incoming_call`. */
    @Synchronized
    fun onIncomingCall(
        callId: String,
        lineId: String,
        from: String,
        to: String?,
        nowMs: Long,
    ): List<TrackerEffect> {
        if (calls.containsKey(callId)) return emptyList()
        calls[callId] = Call(callId, null, Phase.AWAITING_MEDIA_URL, nowMs + inboundTimeoutMs)
        return listOf(TrackerEffect.Send(IncomingCall(callId, lineId, from, to)))
    }

    @Synchronized
    fun onRejectIncoming(msg: RejectIncoming): List<TrackerEffect> {
        val call = calls[msg.callId] ?: return emptyList()
        if (call.phase != Phase.AWAITING_MEDIA_URL) return emptyList()
        calls.remove(call.callId)
        return listOf(TrackerEffect.RejectGsmCall(call.callId))
    }

    // ---- outbound ---------------------------------------------------------

    /** Server `dial`.  Duplicate runs are ignored. */
    @Synchronized
    fun onDial(dial: Dial, nowMs: Long): List<TrackerEffect> {
        if (pendingDials.containsKey(dial.runId) || calls.values.any { it.runId == dial.runId }) {
            return emptyList()
        }
        pendingDials[dial.runId] = PendingDial(dial.runId, nowMs + dialAckDeadlineMs)
        return listOf(TrackerEffect.StartDial(dial.runId, dial.lineId, dial.number))
    }

    /** The adapter will dial: emit `dial_ack` with [callId] (default: a fresh id). */
    @Synchronized
    fun acceptDial(runId: String, callId: String = newCallId()): List<TrackerEffect> {
        if (pendingDials.remove(runId) == null) return emptyList()
        calls[callId] = Call(callId, runId, Phase.AWAITING_MEDIA_URL, null)
        return listOf(TrackerEffect.Send(DialAck(runId, callId)))
    }

    /** The adapter cannot dial: emit `dial_reject` (busy|no_line|not_ready|unsupported). */
    @Synchronized
    fun rejectDial(runId: String, reason: String): List<TrackerEffect> {
        if (pendingDials.remove(runId) == null) return emptyList()
        return listOf(TrackerEffect.Send(DialReject(runId, reason)))
    }

    // ---- shared -----------------------------------------------------------

    /**
     * Server `media_url`.  Inbound: matched by call_id, learns the run_id and stops the
     * 8 s timer.  Outbound: matched by run_id.  Unknown calls (e.g. after our timeout) are ignored.
     */
    @Synchronized
    fun onMediaUrl(media: MediaUrl): List<TrackerEffect> {
        val call = calls[media.callId]
            ?: calls.values.firstOrNull { it.runId == media.runId }
            ?: return emptyList()
        if (call.mediaStarted || call.hangupRequested) return emptyList()
        call.runId = media.runId
        call.phase = Phase.ACTIVE
        call.deadlineMs = null
        call.mediaStarted = true
        return listOf(TrackerEffect.StartMedia(call.callId, media))
    }

    /**
     * Server `hangup`.  Known call: ask the adapter to end it (it stays tracked until the
     * adapter reports a terminal [onCallState]).  Unknown or finished call with a call_id:
     * still emit [TrackerEffect.EndCall] (idempotent), which handles a late dial_ack.
     * Unknown with only a run_id: nothing to end.
     */
    @Synchronized
    fun onHangup(hangup: Hangup): List<TrackerEffect> {
        val call = hangup.callId?.let { calls[it] }
            ?: hangup.runId?.let { run -> calls.values.firstOrNull { it.runId == run } }
        if (call != null) {
            call.hangupRequested = true
            call.deadlineMs = null
            return listOf(TrackerEffect.EndCall(call.callId, "server_hangup"))
        }
        val out = ArrayList<TrackerEffect>()
        if (hangup.runId != null && pendingDials.remove(hangup.runId) != null) {
            out += TrackerEffect.AbortDial(hangup.runId)
        }
        hangup.callId?.let { out += TrackerEffect.EndCall(it, "server_hangup_unknown") }
        return out
    }

    /**
     * The adapter reports a call state.  Emits `call_state` (run_id included once known;
     * unknown calls still report with only the call_id).  Terminal states stop tracking.
     */
    @Synchronized
    fun onCallState(callId: String, state: GatewayCallState, reason: String? = null): List<TrackerEffect> {
        val runId = calls[callId]?.runId
        if (state.isTerminal) calls.remove(callId)
        return listOf(TrackerEffect.Send(CallState(callId, state, runId, reason)))
    }

    /** Expire deadlines at [nowMs]. */
    @Synchronized
    fun tick(nowMs: Long): List<TrackerEffect> {
        val out = ArrayList<TrackerEffect>()
        val expiredCalls = calls.values.filter { c -> c.deadlineMs?.let { nowMs >= it } == true }
        for (c in expiredCalls) {
            calls.remove(c.callId)
            out += TrackerEffect.RejectGsmCall(c.callId)
            out += TrackerEffect.Send(CallState(c.callId, GatewayCallState.FAILED, null, "timeout"))
        }
        val expiredDials = pendingDials.values.filter { nowMs >= it.deadlineMs }
        for (d in expiredDials) {
            pendingDials.remove(d.runId)
            out += TrackerEffect.Send(DialReject(d.runId, "not_ready"))
            out += TrackerEffect.DialTimedOut(d.runId)
        }
        return out
    }

    /** Earliest pending deadline, or null.  Schedule the next [tick] for this time. */
    @Synchronized
    fun nextDeadlineMs(): Long? {
        val a = calls.values.mapNotNull { it.deadlineMs }
        val b = pendingDials.values.map { it.deadlineMs }
        return (a + b).minOrNull()
    }

    /** Calls the phone still holds that the server knows by run_id, for `hello.active_calls`. */
    @Synchronized
    fun activeCalls(): List<ActiveCall> =
        calls.values.filter { it.runId != null }.map { ActiveCall(it.callId, it.runId) }

    /** Number of tracked calls and pending dials (for slot checks and diagnostics). */
    @Synchronized
    fun size(): Int = calls.size + pendingDials.size

    /** Forget everything (service stop). */
    @Synchronized
    fun clear() {
        calls.clear()
        pendingDials.clear()
    }

    companion object {
        const val INBOUND_TIMEOUT_MS = 8_000L
        const val DIAL_ACK_DEADLINE_MS = 4_500L
    }
}
