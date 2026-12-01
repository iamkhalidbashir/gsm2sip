package com.callagent.gateway.bridge

import com.callagent.gateway.rtp.MediaTransport

/**
 * Backend-neutral call control: the signalling link between the GSM bridge
 * ([CallOrchestrator]) and the AI backend.  SIP ([SipCallControl]) and the SayHi
 * Gateway WebSocket protocol both implement it.  Media is a separate concern:
 * the transport only hands out a [MediaTransport] per call via [createMedia].
 *
 * Calls are identified by an opaque `callRef` string.  For an offered GSM call the
 * orchestrator creates the ref; for a backend-initiated dial the transport supplies it.
 *
 * Threading: [Listener] callbacks may arrive on any transport thread.  Methods on this
 * interface can be called from the GsmCallManager callback thread (likely the main thread),
 * so implementations must make sends non-blocking (enqueue, don't wait on the network).
 * Implementations must never hold their own lock while calling [Listener] methods: the
 * orchestrator calls back into the transport (endCall, ...) from inside those callbacks.
 *
 * MEDIA START ORDERING.  [createMedia] must not touch the network.  The orchestrator
 * starts the media session (RtpSession.start) only after the GSM call is ACTIVE.  For SIP
 * that is exactly the pre-refactor order.  For gateway calls the media socket must connect
 * only in MediaTransport.beginMedia(), after local audio is ready; MediaTransport.start()
 * does no network I/O.  Never connect in [createMedia] or while handling [Listener.onMediaReady].
 */
interface CallControlTransport {

    /** Short label for UI log prefixes, e.g. "SIP" or "GATEWAY". */
    val name: String

    /** Text published to the UI (IDLE state info) once connected, e.g. "SIP registered". */
    val readyInfo: String

    /** Set by the orchestrator in start() and cleared (null) in stop(). */
    var listener: Listener?

    /** True while registered / connected and able to take calls. */
    val isReady: Boolean

    /**
     * Capability: [reportCallState] with ANSWERED must not run under the orchestrator's
     * lifecycle lock (it may do I/O).  The orchestrator then calls it unlocked and re-checks the
     * call is still current afterwards.  SIP keeps false (200 OK is sent under the lock, as before).
     */
    val answerOutsideLifecycleLock: Boolean get() = false

    /**
     * Capability: [Listener] callbacks arrive on a transport-owned thread that must not be
     * blocked, so the orchestrator starts media on a worker thread instead of inline.
     */
    val startMediaOnWorker: Boolean get() = false

    /** Transport diagnostics forwarded to the UI log (no secrets, no media URLs). */
    var logSink: ((String) -> Unit)?

    /** Invoked when the link looks dead and the service should rebuild it. */
    var onConnectionLost: (() -> Unit)?

    /** The device network came (back) up.  Transports may reconnect early; SIP ignores it. */
    fun onNetworkAvailable() {}

    /** Connect / register.  Non-blocking.  Throws on immediate failure. */
    fun start()

    /** Disconnect and release everything.  Idempotent. */
    fun stop()

    // ── Inbound: GSM call -> backend ─────────────────────

    /**
     * Offer a ringing (or just-dialled) GSM call to the backend.  Result arrives as
     * [Listener.onMediaReady] (accepted, media can connect) or [Listener.onOfferRejected], or
     * [Listener.onBackendHangup] if the link dies first.  Calling again with the SAME
     * [IncomingOffer.callRef] is a re-offer (the retry path).
     */
    fun offerIncomingCall(offer: IncomingOffer)

    // ── Outbound: backend -> GSM call ────────────────────

    /** Orchestrator accepts a [Listener.onDialRequest] and is starting the GSM dial. */
    fun acceptDial(callRef: String)

    /** Orchestrator refuses a dial request.  reason: "busy" | "no_line" | "not_ready" | "unsupported". */
    fun rejectDial(callRef: String, reason: String)

    // ── State reports and hangup ─────────────────────────

    /**
     * Orchestrator reports GSM progress for the current call.  Used with RINGING and ANSWERED.
     * ANSWERED on a dial request means the GSM call is active: the backend must now be told
     * (SIP: send 200 OK; gateway: call_state answered).  After ANSWERED returns,
     * [createMedia] for that ref may block until media is available.
     */
    fun reportCallState(callRef: String, state: CallState, reason: String? = null)

    /**
     * The bridge is tearing the call down for [reason] (any side).  [outcome] is the best-effort
     * terminal classification (ENDED, BUSY, NO_ANSWER, FAILED).  [callRef] is null if the
     * orchestrator never got a ref; then end whatever call is current.  Must not throw for an
     * unknown / already-ended call.
     */
    fun endCall(callRef: String?, outcome: CallState, reason: String)

    // ── Media ────────────────────────────────────────────

    /**
     * Build (do NOT start) the media transport for [callRef].  Called on a worker thread after
     * the GSM call is active.  For a dial request that was just ANSWERED, may block until the
     * backend supplies media (gateway: waits for media_url) and returns null if the call
     * failed/ended meanwhile or no media is available (SIP: remote RTP port <= 0).
     */
    fun createMedia(callRef: String): CallMedia?

    // ── Types ────────────────────────────────────────────

    data class IncomingOffer(
        val callRef: String,
        val from: String,
        val to: String? = null,
        val line: String? = null,
    )

    data class DialRequest(
        val callRef: String,
        val number: String,
        val line: String? = null,
    )

    enum class CallState { RINGING, ANSWERED, BUSY, NO_ANSWER, FAILED, ENDED }

    enum class ConnectionState {
        /** Registered / connected: ready for calls. */
        CONNECTED,
        /** Link dropped; transport is (re)connecting by itself. */
        DISCONNECTED,
        /** Could not register / authenticate; see info. */
        FAILED,
    }

    /**
     * Result of [Listener.onMediaReady].  [description] and [codec] are for logs only and must
     * not carry secrets (never log a media URL).
     */
    data class MediaReady(val description: String, val codec: String)

    /**
     * Media for one call.  [sessionId] is an int that is unique among live sessions; the audio
     * session uses it for thread/file naming (SIP: the local RTP port).
     */
    class CallMedia(val transport: MediaTransport, val sessionId: Int)

    /** Implemented by [CallOrchestrator]. */
    interface Listener {
        /** Registration / connection state for the UI.  [info] is published as-is. */
        fun onConnectionState(state: ConnectionState, info: String)

        /** Backend refused the offered call (gateway: reject_incoming). Bridge tears down. */
        fun onOfferRejected(callRef: String, reason: String)

        /** Offer accepted and media can be built: orchestrator answers GSM, then starts media. */
        fun onMediaReady(callRef: String, media: MediaReady)

        /** Backend asks to dial [DialRequest.number].  Answer with acceptDial or rejectDial. */
        fun onDialRequest(request: DialRequest)

        /** Backend ended / lost the call (BYE, CANCEL, hangup, media closed, offer timeout). */
        fun onBackendHangup(callRef: String, reason: String)

        // Hooks for transports that retry or time out an offer themselves (SIP).
        // The orchestrator overrides all of them; a gateway backend may ignore them.

        /** True while an offered GSM call is still waiting for the backend and the GSM call exists. */
        fun isOfferPending(): Boolean = false

        /** Bridge is not idle (a call is in progress). */
        fun isBusy(): Boolean = false

        /** Current bridge state name, for transport log lines. */
        fun stateLabel(): String = ""

        /** Re-publish the current bridge state with a new info text (e.g. "SIP retry 1/2"). */
        fun onTransportStatus(info: String) {}

        /** Re-run the offer for the current GSM call (same callRef) after a transport-side delay. */
        fun onOfferRetry() {}
    }
}
