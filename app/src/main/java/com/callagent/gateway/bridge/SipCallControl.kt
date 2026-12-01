package com.callagent.gateway.bridge

import android.util.Log
import com.callagent.gateway.rtp.RtpMediaTransport
import com.callagent.gateway.rtp.RtpPacket
import com.callagent.gateway.sip.SipBuilder
import com.callagent.gateway.sip.SipCall
import com.callagent.gateway.sip.SipClient

/**
 * SIP implementation of [CallControlTransport].  The SIP-specific handling that used to live in
 * CallOrchestrator (SipClient/SipCall listeners, INVITE / 180 / 200 / BYE / CANCEL handling, the
 * INVITE retry loop, the 30 s answer timeout, pending RTP state) moved here unchanged.
 *
 * Log lines keep the "CallOrchestrator" tag so existing logcat filters and acceptance-test
 * greps still match.
 */
class SipCallControl(private val sipClient: SipClient) :
    CallControlTransport, SipClient.Listener, SipCall.Listener {

    override val name = "SIP"
    override val readyInfo = "SIP registered"

    /** Mirrors the old sipClient.listener = orchestrator / = null in start() / stop(). */
    override var listener: CallControlTransport.Listener? = null
        set(value) {
            field = value
            sipClient.listener = if (value != null) this else null
        }

    override val isReady: Boolean get() = sipClient.registered

    override var logSink: ((String) -> Unit)?
        get() = sipClient.logListener
        set(value) { sipClient.logListener = value }

    override var onConnectionLost: (() -> Unit)?
        get() = sipClient.onConnectionLost
        set(value) { sipClient.onConnectionLost = value }

    private var activeSipCall: SipCall? = null
    private var activeRef: String? = null

    /** INVITE handed to the orchestrator via onDialRequest, not yet accepted (not the live leg). */
    private var offeredDialCall: SipCall? = null

    // RTP info of the 200 OK, saved when SIP answers before GSM is picked up.
    private class MediaSnapshot(
        val callRef: String,
        val localPort: Int,
        val addr: String,
        val port: Int,
        val payloadType: Int,
    )
    private var mediaSnapshot: MediaSnapshot? = null

    // SIP call retry: if SIP fails while GSM is ringing, retry before giving up.
    // Transient network issues or socket races can kill the first attempt.
    private var sipCallRetries = 0
    private var retryRef: String? = null
    private val MAX_SIP_RETRIES = 2

    override fun start() {
        sipClient.start()
    }

    override fun stop() {
        sipClient.stop()
    }

    // ── SipClient.Listener ──────────────────────────────

    override fun onRegistered() {
        Log.i(TAG, "SIP registered — ready for calls")
        listener?.onConnectionState(CallControlTransport.ConnectionState.CONNECTED, readyInfo)
    }

    override fun onRegistrationFailed() {
        Log.e(TAG, "SIP registration failed")
        listener?.onConnectionState(CallControlTransport.ConnectionState.FAILED, "SIP registration failed")
    }

    /** Incoming SIP INVITE from Asterisk */
    override fun onIncomingCall(call: SipCall) {
        Log.i(TAG, "Incoming SIP call: ${call.callId}, gsm_forward=${call.gsmForwardNumber}")

        val l = listener
        if (l == null || l.isBusy()) {
            Log.w(TAG, "Busy — rejecting SIP call")
            call.hangup()
            return
        }

        val gsmDest = call.gsmForwardNumber
        if (gsmDest != null) {
            // OUTBOUND flow: Asterisk wants us to dial a GSM number
            offeredDialCall = call
            l.onDialRequest(CallControlTransport.DialRequest(call.callId, gsmDest))
        } else {
            // Unexpected SIP call without forward header — answer anyway
            Log.w(TAG, "SIP INVITE without X-GSM-Forward header, answering directly")
            val rtpPort = allocateRtpPort()
            call.listener = this
            call.accept(rtpPort)
            activeSipCall = call
            activeRef = call.callId
        }
    }

    /** Handles termination from both SipClient.Listener and SipCall.Listener */
    override fun onCallTerminated(call: SipCall) {
        val l = listener
        Log.i(TAG, "SIP call terminated: ${call.callId} (bridge=${l?.stateLabel()}, retries=$sipCallRetries)")
        if (call != activeSipCall) return
        val ref = activeRef ?: call.callId

        // If GSM is still ringing and we haven't exhausted retries, try again.
        // Transient network issues or socket races can kill the first SIP attempt.
        if (l != null && l.isOfferPending() && sipCallRetries < MAX_SIP_RETRIES) {
            sipCallRetries++
            Log.w(TAG, "SIP call failed while GSM ringing — retrying ($sipCallRetries/$MAX_SIP_RETRIES)")
            l.onTransportStatus("SIP retry $sipCallRetries/$MAX_SIP_RETRIES")
            activeSipCall = null
            sipClient.removeCall(call.callId)
            // Retry after a short delay to let any transient issue settle
            Thread({
                try { Thread.sleep(1000) } catch (_: InterruptedException) { return@Thread }
                // The orchestrator re-checks its state (and logs "SIP retry: GSM call gone, aborting").
                listener?.onOfferRetry()
            }, "SIP-Retry-$sipCallRetries").start()
            return
        }

        l?.onBackendHangup(ref, "SIP call ended")
    }

    // ── SipCall.Listener ────────────────────────────────

    override fun onCallAnswered(call: SipCall) {
        Log.i(TAG, "SIP call answered: ${call.callId}")
    }

    override fun onRtpReady(call: SipCall, remoteRtpAddr: String, remoteRtpPort: Int, payloadType: Int) {
        val codecName = when (payloadType) {
            RtpPacket.PT_G722 -> "G.722"
            RtpPacket.PT_PCMA -> "PCMA"
            RtpPacket.PT_PCMU -> "PCMU"
            else -> "PT$payloadType"
        }
        val ref = if (call == activeSipCall) activeRef ?: call.callId else call.callId
        mediaSnapshot = MediaSnapshot(ref, call.localRtpPort, remoteRtpAddr, remoteRtpPort, payloadType)
        listener?.onMediaReady(
            ref,
            CallControlTransport.MediaReady("$remoteRtpAddr:$remoteRtpPort codec=$codecName", codecName),
        )
    }

    // ── CallControlTransport: inbound offer ─────────────

    override fun offerIncomingCall(offer: CallControlTransport.IncomingOffer) {
        if (offer.callRef != retryRef) {
            retryRef = offer.callRef
            sipCallRetries = 0
        }
        val callerNumber = offer.from
        val rtpPort = allocateRtpPort()
        val sipCall = sipClient.makeCall(
            targetExtension = sipClient.username, // call our own extension — Asterisk routes to agent
            localRtpPort = rtpPort,
            callerIdNumber = callerNumber,
            callerIdName = callerNumber
        )
        sipCall.listener = this
        activeSipCall = sipCall
        activeRef = offer.callRef

        Log.i(TAG, "SIP INVITE sent to Asterisk (caller=$callerNumber, rtp=$rtpPort)")

        // Timeout: if Asterisk doesn't answer within 30s, tear down
        Thread({
            Thread.sleep(SIP_CALL_TIMEOUT_MS)
            if (listener?.isOfferPending() == true) {
                Log.w(TAG, "SIP call timeout — Asterisk didn't answer in ${SIP_CALL_TIMEOUT_MS / 1000}s")
                listener?.onBackendHangup(offer.callRef, "Asterisk not answering")
            }
        }, "SIP-Timeout").start()
    }

    // ── CallControlTransport: outbound dial ─────────────

    /** Send 180 Ringing to the SIP caller while GSM dials. */
    override fun acceptDial(callRef: String) {
        val sipCall = offeredDialCall?.takeIf { it.callId == callRef } ?: return
        offeredDialCall = null
        activeSipCall = sipCall
        activeRef = sipCall.callId
        sipCall.originalInvite?.let { invite ->
            val ringing = SipBuilder.ringing180(invite, sipCall.localTag)
            sipClient.sendTo(ringing, sipCall.remoteContactAddress ?: sipClient.serverAddress)
        }
    }

    override fun rejectDial(callRef: String, reason: String) {
        val sipCall = offeredDialCall?.takeIf { it.callId == callRef } ?: return
        offeredDialCall = null
        sipCall.hangup()
    }

    override fun reportCallState(callRef: String, state: CallControlTransport.CallState, reason: String?) {
        // SIP has no use for RINGING (180 went out in acceptDial) or the terminal states
        // (the BYE sent by endCall carries them).  ANSWERED = GSM active: send 200 OK.
        if (state != CallControlTransport.CallState.ANSWERED) return
        val sipCall = activeSipCall ?: return
        val rtpPort = allocateRtpPort()
        sipCall.listener = this
        sipCall.accept(rtpPort)
    }

    override fun endCall(callRef: String?, outcome: CallControlTransport.CallState, reason: String) {
        activeSipCall?.let {
            try {
                if (it.state != SipCall.State.TERMINATED) it.hangup()
            } catch (e: Exception) {
                Log.e(TAG, "Error hanging up SIP: ${e.message}")
            }
            sipClient.removeCall(it.callId)
        }
        activeSipCall = null
        activeRef = null
        offeredDialCall = null
        mediaSnapshot = null
    }

    // ── CallControlTransport: media ─────────────────────

    override fun createMedia(callRef: String): CallControlTransport.CallMedia? {
        mediaSnapshot?.takeIf { it.callRef == callRef }?.let {
            return CallControlTransport.CallMedia(
                RtpMediaTransport(it.localPort, it.addr, it.port, it.payloadType),
                it.localPort,
            )
        }
        // Server-initiated call: read the INVITE's SDP (after accept() set localRtpPort).
        val sipCall = activeSipCall ?: return null
        val addr = sipCall.remoteRtpAddress ?: sipClient.serverDomain
        val port = sipCall.remoteRtpPort
        if (port <= 0) return null
        val localPort = sipCall.localRtpPort
        return CallControlTransport.CallMedia(
            RtpMediaTransport(localPort, addr, port, sipCall.negotiatedPayloadType),
            localPort,
        )
    }

    companion object {
        // Same tag as the pre-refactor CallOrchestrator log lines.
        private const val TAG = "CallOrchestrator"
        private const val SIP_CALL_TIMEOUT_MS = 30_000L
    }
}
