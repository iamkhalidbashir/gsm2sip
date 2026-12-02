package com.callagent.gateway.bridge

import android.content.Context
import android.os.Build
import android.telecom.Call
import android.telecom.DisconnectCause
import android.util.Log
import com.callagent.gateway.BuildConfig
import com.callagent.gateway.RootShell
import com.callagent.gateway.gsm.CallAudioSetupPolicy
import com.callagent.gateway.gsm.GsmCallManager
import com.callagent.gateway.rtp.PlaybackContentSource
import com.callagent.gateway.rtp.RtpMediaTransport
import com.callagent.gateway.rtp.RtpSession
import java.util.concurrent.atomic.AtomicInteger

/**
 * Orchestrates the bidirectional GSM ↔ backend bridge.  Call control (SIP today, the SayHi
 * Gateway protocol as an alternative) sits behind [CallControlTransport]; the SIP-specific code
 * lives in [SipCallControl].  Comments below say "SIP" where the flow is SIP's.
 *
 * Two call flows:
 *
 * INBOUND (someone calls the Israeli SIM):
 *   1. GSM rings → keep ringing, place SIP call to Asterisk
 *   2. Asterisk/agent answers SIP → answer GSM call
 *   3. GSM goes active → RTP starts immediately
 *   4. Audio flows: GSM speaker/mic ↔ RTP/SIP (shared hardware)
 *   5. Either side hangs up → terminate both
 *
 *   Caller hears normal ringing until the agent is ready, then
 *   picks up and hears the agent immediately — no dead air.
 *
 * OUTBOUND (Asterisk wants to call an Israeli number):
 *   1. SIP INVITE arrives with X-GSM-Forward header
 *   2. Dial GSM call to the destination
 *   3. GSM answers → SIP 200 OK
 *   4. Audio flows: SIP RTP ↔ GSM speaker/mic (shared hardware)
 *   5. Either side hangs up → terminate both
 */
class CallOrchestrator(
    private val context: Context,
    private val callControl: CallControlTransport
) : CallControlTransport.Listener, GsmCallManager.Listener {

    private val buildExecutionMode = DiallerExecutionMode.select(
        isDebug = BuildConfig.DEBUG,
        wave1LocalToneEnabled = BuildConfig.WAVE1_LOCAL_TONE,
        wave2SipAudioEnabled = BuildConfig.WAVE2_SIP_AUDIO,
        wave2MicIsolationEnabled = BuildConfig.WAVE2_MIC_ISOLATION,
        wave2ReceiverIsolationEnabled = BuildConfig.WAVE2_RECEIVER_ISOLATION,
        diallerInitiated = false,
    )
    private val playbackContentSource = buildExecutionMode.playbackContentSource
    private var activeDiallerPlan: DiallerActiveRtpPlan = DiallerActiveRtpPlan.StartNormalSipBridge
    @Volatile private var activeAudioSetupPolicy: CallAudioSetupPolicy = CallAudioSetupPolicy.Normal
    private var activeRtpSession: RtpSession? = null
    @Volatile private var activeCallRef: String? = null
    private var activeGsmCall: Call? = null

    /** Identity token for the lifecycle (it compares by reference); one per backend dial request. */
    private class ServerCall(val callRef: String)
    @Volatile private var serverCall: ServerCall? = null
    private val serverInitiatedLifecycle = ServerInitiatedSipToGsmLifecycle<ServerCall>()
    private val callRefCounter = AtomicInteger()
    @Volatile private var gsmWasActive = false
    @Volatile private var ringingReported = false
    @Volatile private var diallerInitiated = false
    @Volatile private var lastStateChangeTime = 0L

    // Pending media: set when the backend answers before GSM is picked up.
    // onGsmCallActive starts media for this call immediately after GSM pickup.
    private var pendingMediaRef: String? = null

    /** Current bridge state */
    @Volatile var bridgeState: BridgeState = BridgeState.IDLE
        private set

    @Volatile var listener: OrchestratorListener? = null

    interface OrchestratorListener {
        fun onStateChanged(state: BridgeState, info: String)
        fun onError(error: String)
        fun onRtpStats(stats: String) {}
    }

    enum class BridgeState {
        IDLE,
        GSM_RINGING,        // Incoming GSM, waiting to answer
        GSM_ANSWERED,        // GSM answered, placing SIP call
        SIP_CALLING,         // SIP INVITE sent, waiting for answer
        SIP_RINGING,         // SIP ringing at Asterisk
        BRIDGED,             // Both sides active, audio flowing
        GSM_DIALING,         // Outbound: dialing GSM number
        TEARING_DOWN         // Hanging up
    }

    fun start() {
        callControl.listener = this
        GsmCallManager.inboundAudioSetupPolicy = buildExecutionMode.audioSetupPolicy
        GsmCallManager.listener = this
        Log.i(TAG, "CallOrchestrator started")
    }

    fun stop() {
        tearDown("Orchestrator stopped")
        callControl.listener = null
        GsmCallManager.listener = null
        GsmCallManager.inboundAudioSetupPolicy = CallAudioSetupPolicy.Normal
    }

    /** Initiate an outgoing GSM call from the dialler, then bridge to SIP */
    fun initiateDiallerCall(number: String) {
        if (bridgeState != BridgeState.IDLE) {
            // Check for stale state: if bridge has been non-IDLE for too long
            // without reaching BRIDGED, force a reset.  This happens on cold boot
            // when InCallService isn't bound yet and call events never arrive.
            val staleMs = System.currentTimeMillis() - lastStateChangeTime
            if (staleMs > STALE_STATE_TIMEOUT_MS) {
                Log.w(TAG, "Bridge stuck in $bridgeState for ${staleMs/1000}s — force resetting")
                forceReset("Stale state: $bridgeState for ${staleMs/1000}s")
            } else {
                Log.w(TAG, "Busy ($bridgeState) — cannot dial from dialler")
                listener?.onError("Busy — cannot dial")
                return
            }
        }
        Log.i(TAG, "Dialler-initiated call to $number")
        val executionMode = DiallerExecutionMode.select(
            isDebug = BuildConfig.DEBUG,
            wave1LocalToneEnabled = BuildConfig.WAVE1_LOCAL_TONE,
            wave2SipAudioEnabled = BuildConfig.WAVE2_SIP_AUDIO,
            wave2MicIsolationEnabled = BuildConfig.WAVE2_MIC_ISOLATION,
            wave2ReceiverIsolationEnabled = BuildConfig.WAVE2_RECEIVER_ISOLATION,
            diallerInitiated = true,
        )
        activeDiallerPlan = executionMode.diallerPlan
        activeAudioSetupPolicy = executionMode.audioSetupPolicy
        Log.w(
            TAG,
            "DIAGNOSTIC_MODE source=${executionMode.playbackContentSource.javaClass.simpleName} " +
                "plan=${executionMode.diallerPlan.javaClass.simpleName} " +
                "policy=${executionMode.audioSetupPolicy.javaClass.simpleName}",
        )
        diallerInitiated = true
        lastStateChangeTime = System.currentTimeMillis()
        bridgeState = BridgeState.GSM_DIALING
        listener?.onStateChanged(bridgeState, "Dialing $number")
        if (!GsmCallManager.makeCall(context, number, activeAudioSetupPolicy)) {
            listener?.onError("Audio isolation failed — call not placed")
            tearDown("Audio isolation failed")
            return
        }

        // Timeout: if GSM doesn't go active within 45s, tear down.
        // On cold boot, InCallService may not be bound, so call events
        // never arrive and the bridge gets stuck in GSM_DIALING.
        Thread({
            Thread.sleep(GSM_DIAL_TIMEOUT_MS)
            if (bridgeState == BridgeState.GSM_DIALING) {
                Log.w(TAG, "GSM dial timeout — no call events in ${GSM_DIAL_TIMEOUT_MS / 1000}s")
                tearDown("GSM dial timeout")
            }
        }, "GSM-Dial-Timeout").start()
    }

    // ── CallControlTransport.Listener ───────────────────

    override fun onConnectionState(state: CallControlTransport.ConnectionState, info: String) {
        when (state) {
            CallControlTransport.ConnectionState.CONNECTED,
            CallControlTransport.ConnectionState.DISCONNECTED -> {
                if (shouldPublishRegistrationReadiness(bridgeState)) {
                    listener?.onStateChanged(BridgeState.IDLE, info)
                } else {
                    Log.i(TAG, "$info during $bridgeState — preserving active bridge")
                }
            }
            CallControlTransport.ConnectionState.FAILED -> listener?.onError(info)
        }
    }

    /** Backend asks us to dial a GSM number — this is the OUTBOUND flow trigger */
    override fun onDialRequest(request: CallControlTransport.DialRequest) {
        val gsmDestination = request.number
        if (bridgeState != BridgeState.IDLE) {
            Log.w(TAG, "Busy — rejecting dial request")
            callControl.rejectDial(request.callRef, "busy")
            return
        }
        Log.i(TAG, "Outbound flow: dialing GSM $gsmDestination")

        activeCallRef = request.callRef
        bridgeState = BridgeState.GSM_DIALING
        listener?.onStateChanged(bridgeState, "Dialing $gsmDestination")

        // Tell the backend we accepted (SIP: 180 Ringing) while GSM dials
        callControl.acceptDial(request.callRef)

        // Dial via GSM SIM
        activeAudioSetupPolicy = buildExecutionMode.audioSetupPolicy
        val call = ServerCall(request.callRef)
        serverCall = call
        ringingReported = false
        serverInitiatedLifecycle.begin(call, activeAudioSetupPolicy)
        if (!GsmCallManager.makeCall(context, gsmDestination, activeAudioSetupPolicy)) {
            listener?.onError("Audio isolation failed — call not placed")
            tearDown("Audio isolation failed", CallControlTransport.CallState.FAILED)
        }
    }

    /** Backend ended (or lost) the call; also the offer-timeout path. */
    override fun onBackendHangup(callRef: String, reason: String) {
        serverCall?.takeIf { it.callRef == callRef }?.let { serverInitiatedLifecycle.cancel(it) }
        if (callRef != activeCallRef) return
        tearDown(reason)
    }

    override fun onOfferRejected(callRef: String, reason: String) {
        if (callRef != activeCallRef) return
        Log.w(TAG, "Backend rejected the offered call: $reason")
        tearDown("Backend rejected call: $reason")
    }

    override fun isBusy(): Boolean = bridgeState != BridgeState.IDLE

    override fun isOfferPending(): Boolean =
        (bridgeState == BridgeState.SIP_CALLING || bridgeState == BridgeState.SIP_RINGING) &&
            activeGsmCall != null

    override fun stateLabel(): String = bridgeState.toString()

    override fun onTransportStatus(info: String) {
        listener?.onStateChanged(bridgeState, info)
    }

    override fun onOfferRetry() {
        if (bridgeState != BridgeState.SIP_CALLING && bridgeState != BridgeState.SIP_RINGING) return
        activeGsmCall?.let { handleInboundFlow(it) }
            ?: Log.e(TAG, "SIP retry: GSM call gone, aborting")
    }

    // ── GsmCallManager.Listener ─────────────────────────

    /** Incoming GSM call — this is the INBOUND flow trigger */
    override fun onIncomingGsmCall(call: Call, number: String) {
        Log.i(TAG, "Incoming GSM call from $number")

        if (bridgeState != BridgeState.IDLE) {
            Log.w(TAG, "Busy — rejecting GSM call")
            GsmCallManager.rejectCall(call)
            return
        }

        activeCallRef = newCallRef()
        bridgeState = BridgeState.GSM_RINGING
        activeGsmCall = call
        // Same policy as the server-initiated path: used by answerCall and by startRtp.
        activeAudioSetupPolicy = buildExecutionMode.audioSetupPolicy
        listener?.onStateChanged(bridgeState, "GSM call from $number")

        // Don't answer GSM yet — place SIP call to Asterisk first.
        // When the agent answers on SIP, we'll answer GSM so the caller
        // hears the agent immediately with no dead air.
        // The caller hears normal ringing in the meantime.
        Log.i(TAG, "GSM ringing from $number — placing SIP call first")
        Thread({ handleInboundFlow(call) }, "SIP-OutCall").start()
    }

    /** GSM call is now active (answered) */
    override fun onGsmCallActive(call: Call) {
        Log.i(TAG, "GSM call active")
        activeGsmCall = call
        gsmWasActive = true

        serverInitiatedLifecycle.takeForGsmActive()?.let { pending ->
            bridgeState = BridgeState.BRIDGED
            listener?.onStateChanged(bridgeState, "Bridged (outbound)")
            Thread({
                val dial = pending.call
                activeAudioSetupPolicy = pending.audioSetupPolicy
                // GSM is active: tell the backend (SIP: 200 OK with our SDP).
                if (callControl.answerOutsideLifecycleLock) {
                    // Gateway: the report may do I/O, so don't hold the lifecycle lock.
                    if (!serverInitiatedLifecycle.isCurrent(pending)) return@Thread
                    callControl.reportCallState(dial.callRef, CallControlTransport.CallState.ANSWERED)
                    if (!serverInitiatedLifecycle.isCurrent(pending)) return@Thread
                } else if (!serverInitiatedLifecycle.runIfCurrent(pending) {
                        callControl.reportCallState(
                            dial.callRef, CallControlTransport.CallState.ANSWERED,
                        )
                    }
                ) return@Thread

                val media = callControl.createMedia(dial.callRef)
                if (media != null) {
                    if (!serverInitiatedLifecycle.isCurrent(pending)) return@Thread
                    val session = startRtp(media)
                    if (!serverInitiatedLifecycle.isCurrent(pending)) {
                        session.stop()
                        if (activeRtpSession === session) activeRtpSession = null
                        return@Thread
                    }
                }
                Log.i(TAG, "Outbound bridge established")
            }, "SIP-Bridge").start()
            return
        }

        when (bridgeState) {
            BridgeState.SIP_CALLING, BridgeState.SIP_RINGING -> {
                // INBOUND flow: GSM answered (triggered from onRtpReady).
                // SIP agent is ready — start RTP immediately so caller
                // hears the agent from the first moment.
                val mediaRef = pendingMediaRef
                pendingMediaRef = null

                if (mediaRef != null) {
                    Thread({
                        if (startMedia(mediaRef) == null) return@Thread
                        // Guard: tearDown may have run while startRtp was blocking
                        // (AudioRecord retries take 30+ seconds on cold boot).
                        // Don't overwrite IDLE — that causes "Busy" on next call.
                        if (bridgeState == BridgeState.IDLE || bridgeState == BridgeState.TEARING_DOWN) {
                            Log.w(TAG, "Bridge torn down during RTP setup — not transitioning to BRIDGED")
                            return@Thread
                        }
                        bridgeState = BridgeState.BRIDGED
                        listener?.onStateChanged(bridgeState, "Bridged (inbound)")
                        Log.i(TAG, "Inbound bridge established — zero dead air")
                    }, "RTP-Start").start()
                } else {
                    // Edge case: GSM answered but SIP RTP info not ready yet.
                    // This shouldn't happen in normal flow since we answer GSM
                    // from onRtpReady, but handle gracefully.
                    Log.w(TAG, "GSM active but no pending RTP info — waiting for SIP")
                    bridgeState = BridgeState.GSM_ANSWERED
                }
            }
            BridgeState.GSM_DIALING -> {
                if (diallerInitiated) {
                    diallerInitiated = false
                    if (activeDiallerPlan === DiallerActiveRtpPlan.StartWave1LoopbackTone) {
                        bridgeState = BridgeState.BRIDGED
                        listener?.onStateChanged(bridgeState, "Wave 1 local tone")
                        Thread({
                            val localPort = allocateRtpPort()
                            Log.w(
                                TAG,
                                "WAVE1_LOOPBACK start local=$localPort remote=" +
                                    "${Wave1LoopbackRtpEndpoint.remoteAddress}:" +
                                    "${Wave1LoopbackRtpEndpoint.remotePort} " +
                                    "payload=${Wave1LoopbackRtpEndpoint.payloadType}",
                            )
                            startRtp(
                                CallControlTransport.CallMedia(
                                    RtpMediaTransport(
                                        localPort,
                                        Wave1LoopbackRtpEndpoint.remoteAddress,
                                        Wave1LoopbackRtpEndpoint.remotePort,
                                        Wave1LoopbackRtpEndpoint.payloadType,
                                    ),
                                    localPort,
                                ),
                            )
                            if (bridgeState == BridgeState.IDLE || bridgeState == BridgeState.TEARING_DOWN) {
                                Log.w(TAG, "Wave 1 torn down during RTP setup")
                                return@Thread
                            }
                            Log.i(TAG, "Wave 1 loopback tone bridge started")
                        }, "Wave1-RTP-Start").start()
                    } else {
                        // DIALLER flow: GSM active → place SIP call to Asterisk (like inbound)
                        bridgeState = BridgeState.GSM_ANSWERED
                        listener?.onStateChanged(bridgeState, if (callControl.name == "SIP") "GSM answered, calling Asterisk" else "GSM answered, offering call to backend")
                        Thread({ handleInboundFlow(call) }, "SIP-OutCall").start()
                    }
                } else {
                    Log.w(TAG, "GSM active without a pending server-initiated SIP call")
                }
            }
            else -> {}
        }
    }

    override fun onGsmCallStateChanged(call: Call, state: Int) {
        val stateStr = when (state) {
            Call.STATE_DIALING -> "DIALING"
            Call.STATE_RINGING -> "RINGING"
            Call.STATE_ACTIVE -> "ACTIVE"
            Call.STATE_DISCONNECTED -> "DISCONNECTED"
            else -> "OTHER($state)"
        }
        Log.d(TAG, "GSM state: $stateStr")

        // Track the GSM call object as soon as we see it, so teardown works
        // even if the call never reaches ACTIVE (e.g. wrong number, rejected)
        if (activeGsmCall == null && bridgeState != BridgeState.IDLE) {
            activeGsmCall = call
        }

        // Backend-initiated dial: tell the backend once that the GSM side is ringing.
        if (state == Call.STATE_DIALING && !ringingReported && serverCall != null) {
            ringingReported = true
            serverCall?.let {
                callControl.reportCallState(it.callRef, CallControlTransport.CallState.RINGING)
            }
        }

        if (state == Call.STATE_DISCONNECTED && bridgeState != BridgeState.IDLE) {
            val outcome = classifyGsmEnd(
                call.details?.disconnectCause?.code,
                gsmWasActive,
                backendInitiated = serverCall != null,
            )
            tearDown("GSM call disconnected", outcome)
        }
    }

    override fun onGsmCallEnded(call: Call) {
        Log.i(TAG, "GSM call ended")
        // Tear down if this is our tracked call, OR if we're in a call state
        // but activeGsmCall was never set (call failed before going ACTIVE)
        if (call == activeGsmCall ||
            (activeGsmCall == null && bridgeState != BridgeState.IDLE)) {
            // onGsmCallEnded can arrive before the DISCONNECTED state change, so classify here too.
            tearDown(
                "GSM call ended",
                classifyGsmEnd(call.details?.disconnectCause?.code, gsmWasActive, serverCall != null),
            )
        }
    }

    // ── Media ready (backend accepted the offered call) ──

    override fun onMediaReady(callRef: String, media: CallControlTransport.MediaReady) {
        val codecName = media.codec
        Log.i(TAG, "RTP ready: ${media.description} bridgeState=$bridgeState")

        // Only a late event for a call we already tore down (e.g. a late SIP 200 OK) or a
        // gateway event for another call.  HEAD surfaced the late-200 case as a UI error
        // without sending BYE; keep that.
        if (callRef != activeCallRef) {
            Log.w(TAG, "onMediaReady ignored — $callRef is not the active call")
            listener?.onError("RTP ready but bridge state wrong: $bridgeState")
            return
        }

        if (bridgeState == BridgeState.SIP_CALLING || bridgeState == BridgeState.SIP_RINGING) {
            // Check if GSM is already active (dialler-initiated calls).
            // For inbound calls GSM is still ringing — answer it and wait for
            // onGsmCallActive to start RTP.  For dialler calls GSM is already
            // active so onGsmCallActive won't fire again — start RTP now.
            val gsmAlreadyActive = GsmCallManager.isCallActive

            if (gsmAlreadyActive) {
                Log.i(TAG, "SIP answered (codec=$codecName) — GSM already active, starting RTP now")
                Thread({
                    if (startMedia(callRef) == null) return@Thread
                    if (bridgeState == BridgeState.IDLE || bridgeState == BridgeState.TEARING_DOWN) {
                        Log.w(TAG, "Bridge torn down during RTP setup — not transitioning to BRIDGED")
                        return@Thread
                    }
                    bridgeState = BridgeState.BRIDGED
                    listener?.onStateChanged(bridgeState, "Bridged (dialler)")
                    Log.i(TAG, "Dialler bridge established (codec=$codecName)")
                }, "RTP-Start").start()
            } else {
                // INBOUND flow: SIP/agent answered — remember the call and answer GSM.
                // When GSM goes active (onGsmCallActive), RTP starts immediately
                // so the caller hears the agent from the first moment.
                pendingMediaRef = callRef

                Log.i(TAG, "SIP answered (codec=$codecName) — answering GSM call now")
                activeGsmCall?.let { GsmCallManager.answerCall(it, activeAudioSetupPolicy) }
                    ?: Log.e(TAG, "SIP answered but no active GSM call to answer!")
            }
        } else if (bridgeState == BridgeState.GSM_ANSWERED) {
            // Edge case: GSM was already answered (e.g. user picked up manually)
            // before SIP was ready.  Start RTP now.
            if (callControl.startMediaOnWorker) {
                // Don't block the transport's callback thread with audio setup.
                Thread({
                    if (startMedia(callRef) == null) return@Thread
                    if (bridgeState == BridgeState.IDLE || bridgeState == BridgeState.TEARING_DOWN) return@Thread
                    bridgeState = BridgeState.BRIDGED
                    listener?.onStateChanged(bridgeState, "Bridged (inbound)")
                    Log.i(TAG, "Bridge established (codec=$codecName)")
                }, "RTP-Start").start()
                return
            }
            if (startMedia(callRef) == null) return
            bridgeState = BridgeState.BRIDGED
            listener?.onStateChanged(bridgeState, "Bridged (inbound)")
            Log.i(TAG, "Bridge established (codec=$codecName)")
        } else {
            Log.w(TAG, "onRtpReady ignored — bridgeState=$bridgeState (expected SIP_CALLING or SIP_RINGING)")
            listener?.onError("RTP ready but bridge state wrong: $bridgeState")
            Log.i(TAG, "Inbound bridge established — GSM was already active (codec=$codecName)")
        }
    }

    // ── Inbound flow (GSM → backend) ────────────────────

    private fun handleInboundFlow(gsmCall: Call) {
        val callerNumber = gsmCall.details?.handle?.schemeSpecificPart ?: "unknown"
        Log.i(TAG, "Inbound flow: placing SIP call for GSM caller $callerNumber")

        bridgeState = BridgeState.SIP_CALLING
        listener?.onStateChanged(bridgeState, "${if (callControl.name == "SIP") "Calling Asterisk" else "Offering call to backend"} for $callerNumber")

        val callRef = activeCallRef ?: newCallRef().also { activeCallRef = it }
        callControl.offerIncomingCall(
            CallControlTransport.IncomingOffer(callRef = callRef, from = callerNumber)
        )
    }

    private fun newCallRef(): String =
        "c-${System.currentTimeMillis()}-${callRefCounter.incrementAndGet()}"

    // ── RTP ─────────────────────────────────────────────

    /** Build the media for [callRef] and start it; null (and tear down) if none is available. */
    private fun startMedia(callRef: String): RtpSession? {
        val media = callControl.createMedia(callRef)
        if (media == null) {
            Log.e(TAG, "No media available for call $callRef")
            tearDown("No media available")
            return null
        }
        return startRtp(media)
    }

    private fun startRtp(media: CallControlTransport.CallMedia): RtpSession {
        // Re-assert RECORD_AUDIO appops SYNCHRONOUSLY before AudioRecord
        // creation.  Must complete before RtpSession.start() so AudioFlinger
        // sees "allow" when the record thread begins reading.  Running async
        // caused a race: AudioRecord started reading silence (denied) before
        // the appops command finished.  RtpSession also periodically re-asserts
        // appops in its timeoutLoop for screen-off resilience.
        forceAllowRecordAudio()

        activeRtpSession?.stop()
        if (playbackContentSource === PlaybackContentSource.Wave1LocalTone) {
            Log.w(TAG, "WAVE1_TONE explicitly enabled for this debug build")
        }
        val session = RtpSession(
            context,
            media.sessionId,
            media.transport,
            playbackContentSource,
            activeAudioSetupPolicy,
        )
        session.listener = object : RtpSession.Listener {
            override fun onRtpStarted() {
                Log.i(TAG, "RTP session started")
            }
            override fun onRtpStopped() {
                Log.i(TAG, "RTP session stopped")
            }
            override fun onRtpError(error: String) {
                Log.e(TAG, "RTP error: $error")
                listener?.onError("RTP: $error")
            }
            override fun onRtpFatalFailure(error: String) {
                Log.e(TAG, "Fatal RTP failure: $error")
                listener?.onError("RTP: $error")
                tearDown("Fatal RTP failure")
            }
            override fun onRtpTimeout() {
                Log.w(TAG, "RTP timeout — no audio from Asterisk, tearing down")
                tearDown("RTP timeout")
            }
            override fun onRtpStats(stats: String) {
                listener?.onRtpStats(stats)
            }
            override fun onWave1LocalToneComplete() {
                tearDown("Wave 1 local tone complete")
            }
        }
        session.start()
        activeRtpSession = session
        return session
    }

    // ── Teardown ────────────────────────────────────────

    @Synchronized
    private fun tearDown(
        reason: String,
        outcome: CallControlTransport.CallState = CallControlTransport.CallState.ENDED,
    ) {
        if (bridgeState == BridgeState.IDLE || bridgeState == BridgeState.TEARING_DOWN) return
        bridgeState = BridgeState.TEARING_DOWN
        diallerInitiated = false
        Log.i(TAG, "Tearing down bridge: $reason")

        try {
            activeRtpSession?.stop()
            activeRtpSession = null

            try {
                callControl.endCall(activeCallRef, outcome, reason)
            } catch (e: Exception) {
                Log.e(TAG, "Error ending backend call: ${e.message}")
            }
            activeCallRef = null
            serverCall = null
            serverInitiatedLifecycle.clear()

            activeGsmCall?.let { call ->
                try {
                    // Always disconnect — not just when ACTIVE.  If the SIP
                    // call fails before GSM is answered, the ringing GSM call
                    // was left dangling (S4 Mini: "second call never answered").
                    // Call.disconnect() works for RINGING, DIALING, and ACTIVE.
                    call.disconnect()
                } catch (e: Exception) {
                    Log.e(TAG, "Error disconnecting GSM: ${e.message}")
                }
            }
            activeGsmCall = null
            pendingMediaRef = null
        } finally {
            gsmWasActive = false
            GsmCallManager.restorePreparedAudioIfIdle(context)
            activeAudioSetupPolicy = CallAudioSetupPolicy.Normal
            bridgeState = BridgeState.IDLE
            lastStateChangeTime = System.currentTimeMillis()
            listener?.onStateChanged(BridgeState.IDLE, reason)
            Log.i(TAG, "Bridge torn down: $reason")
        }
    }

    // ── Utility ─────────────────────────────────────────

    /**
     * Force-allow RECORD_AUDIO via appops using root (Magisk).
     *
     * Android's AppOpsService revokes RECORD_AUDIO (app op 27) for
     * foreground services when the screen is off.  This must be
     * re-asserted before EVERY call, not just at startup.
     *
     * CRITICAL: Must use --uid flag to set the UID-level mode.
     * `appops set <pkg>` sets the package mode, but AudioFlinger checks
     * the UID mode (set by PermissionController).  UID mode overrides
     * package mode, so without --uid the allow is ineffective on cold boot.
     */
    private fun forceAllowRecordAudio() {
        try {
            val pkg = context.packageName
            val t0 = System.currentTimeMillis()
            // Capture all output (2>&1) for diagnosis.  appops get is LAST
            // so exit code reflects verification, not a stray killall.
            val autoRevoke = if (Build.VERSION.SDK_INT >= 30)
                "appops set $pkg AUTO_REVOKE_PERMISSIONS_IF_UNUSED ignore 2>&1; " else ""
            val uidFlag = if (Build.VERSION.SDK_INT >= 29) "--uid " else ""
            val result = RootShell.execForOutput(
                "killall com.google.android.permissioncontroller 2>/dev/null; " +
                "killall com.android.permissioncontroller 2>/dev/null; " +
                "pm grant $pkg android.permission.RECORD_AUDIO 2>&1; " +
                autoRevoke +
                "appops set ${uidFlag}$pkg RECORD_AUDIO allow 2>&1; " +
                "appops set $pkg RECORD_AUDIO allow 2>&1; " +
                "killall com.google.android.permissioncontroller 2>/dev/null; " +
                "killall com.android.permissioncontroller 2>/dev/null; " +
                "appops get ${uidFlag}$pkg RECORD_AUDIO 2>&1"
            )
            val elapsed = System.currentTimeMillis() - t0
            val allowed = result.contains("allow", ignoreCase = true)
            Log.i(TAG, "appops RECORD_AUDIO: [$result] ok=$allowed (${elapsed}ms)")

            if (!allowed) {
                val fb = RootShell.execForOutput(
                    "cmd appops set ${uidFlag}$pkg RECORD_AUDIO allow 2>&1; " +
                    "cmd appops set $pkg RECORD_AUDIO allow 2>&1; " +
                    "cmd appops get ${uidFlag}$pkg RECORD_AUDIO 2>&1"
                )
                Log.w(TAG, "appops fallback cmd: [$fb]")
            } else {
                Log.d(TAG, "appops RECORD_AUDIO verified: allow")
            }
        } catch (e: Exception) {
            Log.w(TAG, "appops force-allow failed: ${e.message}")
        }
    }

    /** Force-reset bridge to IDLE, clearing all state.  Used to recover from
     *  stale states where the normal tearDown path was never triggered. */
    @Synchronized
    private fun forceReset(reason: String) {
        Log.w(TAG, "Force-resetting bridge: $reason")
        try {
            activeRtpSession?.stop()
        } catch (_: Exception) {}
        activeRtpSession = null
        try {
            callControl.endCall(activeCallRef, CallControlTransport.CallState.ENDED, reason)
        } catch (_: Exception) {}
        activeCallRef = null
        serverCall = null
        serverInitiatedLifecycle.clear()
        try {
            activeGsmCall?.disconnect()
        } catch (_: Exception) {}
        activeGsmCall = null
        pendingMediaRef = null
        gsmWasActive = false
        diallerInitiated = false
        GsmCallManager.restoreReceiverIsolationVolumeForTeardown()
        GsmCallManager.restorePreparedAudioIfIdle(context)
        activeAudioSetupPolicy = CallAudioSetupPolicy.Normal
        bridgeState = BridgeState.IDLE
        lastStateChangeTime = System.currentTimeMillis()
        listener?.onStateChanged(BridgeState.IDLE, reason)
        Log.i(TAG, "Bridge force-reset complete: $reason")
    }

    companion object {
        internal fun shouldPublishRegistrationReadiness(current: BridgeState): Boolean =
            current == BridgeState.IDLE

        /**
         * Best-effort terminal classification of a GSM call that ended, from the telecom
         * disconnect cause.  A call that was ever active, or an inbound call (GSM caller
         * gave up while ringing), is ENDED; only backend-initiated dials can be BUSY / NO_ANSWER / FAILED.
         */
        internal fun classifyGsmEnd(
            disconnectCauseCode: Int?,
            wasActive: Boolean,
            backendInitiated: Boolean,
        ): CallControlTransport.CallState = when {
            // Inbound call (the GSM caller hung up while ringing) is ENDED, not a failure.
            wasActive || !backendInitiated || disconnectCauseCode == null ->
                CallControlTransport.CallState.ENDED
            disconnectCauseCode == DisconnectCause.BUSY -> CallControlTransport.CallState.BUSY
            disconnectCauseCode == DisconnectCause.REMOTE ||
                disconnectCauseCode == DisconnectCause.MISSED ||
                disconnectCauseCode == DisconnectCause.CANCELED ||
                disconnectCauseCode == DisconnectCause.REJECTED -> CallControlTransport.CallState.NO_ANSWER
            else -> CallControlTransport.CallState.FAILED
        }

        private const val TAG = "CallOrchestrator"
        private const val GSM_DIAL_TIMEOUT_MS = 45_000L
        /** If bridge is non-IDLE for this long, consider it stale */
        private const val STALE_STATE_TIMEOUT_MS = 60_000L
    }
}
