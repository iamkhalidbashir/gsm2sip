package com.callagent.gateway.bridge

import android.util.Log
import com.callagent.gateway.phonegateway.ActiveCall
import com.callagent.gateway.phonegateway.CallState as WireCallState
import com.callagent.gateway.phonegateway.ClientMessage
import com.callagent.gateway.phonegateway.GatewayControlConnection
import com.callagent.gateway.phonegateway.Dial
import com.callagent.gateway.phonegateway.ExecutorGatewayScheduler
import com.callagent.gateway.phonegateway.GatewayCallState
import com.callagent.gateway.phonegateway.GatewayCallTracker
import com.callagent.gateway.phonegateway.GatewayConnectionState
import com.callagent.gateway.phonegateway.GatewayControlListener
import com.callagent.gateway.phonegateway.GatewayScheduler
import com.callagent.gateway.phonegateway.Hangup
import com.callagent.gateway.phonegateway.HelloLine
import com.callagent.gateway.phonegateway.MediaUrl
import com.callagent.gateway.phonegateway.RejectIncoming
import com.callagent.gateway.phonegateway.ServerError
import com.callagent.gateway.phonegateway.TrackerEffect
import com.callagent.gateway.phonegateway.Welcome
import com.callagent.gateway.rtp.MediaTransport
import com.callagent.gateway.rtp.WsAudioFormat
import com.callagent.gateway.rtp.WsMediaTransport
import java.util.ArrayDeque
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicInteger

/** The control socket as [GatewayCallControl] sees it (a seam for tests). */
interface GatewayLink {
    val isReady: Boolean
    fun start()
    fun stop()

    /** Drop the current socket and connect at once (network came back). */
    fun reconnectNow()
    fun send(message: ClientMessage): Boolean
}

/** Builds one single-use [GatewayLink] per [GatewayCallControl.start]. */
fun interface GatewayLinkFactory {
    fun create(
        lines: () -> List<HelloLine>,
        activeCalls: () -> List<ActiveCall>,
        listener: GatewayControlListener,
        scheduler: GatewayScheduler,
    ): GatewayLink
}

fun interface GatewayMediaFactory {
    fun create(url: String, format: WsAudioFormat, onClosed: (String) -> Unit): MediaTransport
}

/**
 * [CallControlTransport] over Phone Gateway protocol 1 (docs/phone-gateway/plan-v4.2.md).
 *
 * Wire-level call bookkeeping lives in [GatewayCallTracker]; this class turns its effects into
 * [CallControlTransport.Listener] calls and orchestrator calls into protocol messages.
 *
 * Threading: the control connection's scheduler thread runs the tracker tick (every
 * [TICK_MS]) and delivers server messages.  Everything the orchestrator listens to is
 * dispatched, in order, on a separate callback executor, so a slow orchestrator never stalls
 * the heartbeat.  The internal lock guards only plain collections and is never held while
 * calling the listener, the tracker's effects, the link or the media factory.
 *
 * Never logs the token or a media URL.
 */
class GatewayCallControl(
    private val lineId: String,
    private val lineNumber: String?,
    private val linkFactory: GatewayLinkFactory,
    private val mediaFactory: GatewayMediaFactory = GatewayMediaFactory { url, fmt, onClosed ->
        WsMediaTransport(url, fmt, onClosed)
    },
    private val tracker: GatewayCallTracker = GatewayCallTracker(),
    private val newScheduler: () -> GatewayScheduler = { ExecutorGatewayScheduler() },
    /** Null: own a single-thread executor per start().  Tests pass a direct executor. */
    private val callbackExecutorOverride: Executor? = null,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val mediaWaitMs: Long = MEDIA_WAIT_MS,
    private val log: (String) -> Unit = { Log.i(TAG, it) },
) : CallControlTransport {

    override val name = "GATEWAY"
    override val readyInfo = READY_INFO
    override var listener: CallControlTransport.Listener? = null
    override var logSink: ((String) -> Unit)? = null
    override var onConnectionLost: (() -> Unit)? = null
    override val answerOutsideLifecycleLock = true
    override val startMediaOnWorker = true

    @Volatile private var link: GatewayLink? = null
    @Volatile private var lineAccepted = false
    @Volatile private var stopRequested = false
    private var ownExecutor: ExecutorService? = null
    @Volatile private var callbackExecutor: Executor? = null

    override val isReady: Boolean get() = lineAccepted && link?.isReady == true

    /** Terminal call_states that could not be sent (link not READY); flushed after the next welcome. */
    private val pendingTerminal = ArrayDeque<ClientMessage>()
    @Volatile private var lastNudgeMs = Long.MIN_VALUE

    // Guarded by lock.
    private val lock = Object()
    /** Calls we still owe a terminal call_state for. */
    private val live = HashSet<String>()
    private val inboundRefs = HashSet<String>()
    private val outboundRefs = HashSet<String>()
    private val runByRef = HashMap<String, String>()
    private val refByRun = HashMap<String, String>()
    private val mediaByRef = HashMap<String, MediaUrl>()

    private fun uiLog(msg: String) {
        log(msg)
        logSink?.invoke(msg)
    }

    // ── lifecycle ────────────────────────────────────────

    @Synchronized
    override fun start() {
        if (link != null) return
        stopRequested = false
        lineAccepted = false
        val scheduler = newScheduler()
        var created: ExecutorService? = null
        try {
            callbackExecutor = callbackExecutorOverride ?: Executors.newSingleThreadExecutor { r ->
                Thread(r, "gateway-callbacks").apply { isDaemon = true }
            }.also { created = it }
            val l = linkFactory.create(
                lines = { listOf(HelloLine(lineId, lineNumber)) },
                activeCalls = { tracker.activeCalls() },
                listener = ControlListener(),
                scheduler = scheduler,
            )
            link = l
            ownExecutor = created
            scheduler.scheduleRepeating(TICK_MS, Runnable {
                try {
                    execute(track { tracker.tick(clock()) })
                } catch (e: Exception) {
                    log("tick error ${e.javaClass.simpleName}")
                }
            })
            l.start()
        } catch (e: Exception) {
            link = null
            callbackExecutor = null
            ownExecutor = null
            scheduler.shutdown()
            created?.shutdown()
            throw e
        }
    }

    override fun onNetworkAvailable() {
        if (isReady || stopRequested) return
        val now = clock()
        if (lastNudgeMs != Long.MIN_VALUE && now - lastNudgeMs < NUDGE_DEBOUNCE_MS) return
        lastNudgeMs = now
        link?.reconnectNow()
    }

    @Synchronized
    override fun stop() {
        stopRequested = true
        lineAccepted = false
        link?.stop()
        link = null
        tracker.clear()
        synchronized(lock) {
            live.clear(); inboundRefs.clear(); outboundRefs.clear()
            runByRef.clear(); refByRun.clear(); mediaByRef.clear()
            lock.notifyAll()
        }
        synchronized(pendingTerminal) { pendingTerminal.clear() }
        ownExecutor?.shutdown()
        ownExecutor = null
    }

    // ── inbound ──────────────────────────────────────────

    override fun offerIncomingCall(offer: CallControlTransport.IncomingOffer) {
        if (!isReady) {
            uiLog("Gateway not connected — rejecting incoming call at once")
            post { listener?.onOfferRejected(offer.callRef, "not_ready") }
            return
        }
        val effects = synchronized(lock) {
            live.add(offer.callRef)
            inboundRefs.add(offer.callRef)
            tracker.onIncomingCall(
                callId = offer.callRef,
                lineId = offer.line ?: lineId,
                from = offer.from,
                to = offer.to,
                nowMs = clock(),
            )
        }
        execute(effects)
    }

    // ── outbound ─────────────────────────────────────────

    override fun acceptDial(callRef: String) {
        val effects = synchronized(lock) {
            val runId = runByRef[callRef] ?: return
            tracker.acceptDial(runId, callRef).also { if (it.isNotEmpty()) live.add(callRef) }
        }
        execute(effects)
    }

    override fun rejectDial(callRef: String, reason: String) {
        val effects = synchronized(lock) {
            outboundRefs.remove(callRef)
            val runId = refByRun.entries.firstOrNull { it.value == callRef }?.key ?: return
            refByRun.remove(runId)
            runByRef.remove(callRef)
            tracker.rejectDial(runId, reason)
        }
        execute(effects)
    }

    // ── state reports ────────────────────────────────────

    override fun reportCallState(callRef: String, state: CallControlTransport.CallState, reason: String?) {
        val effects = synchronized(lock) {
            if (callRef !in live) return
            tracker.onCallState(callRef, state.toWire(), reason?.take(MAX_REASON))
        }
        execute(effects)
    }

    override fun endCall(callRef: String?, outcome: CallControlTransport.CallState, reason: String) {
        val effects = synchronized(lock) {
            val ref = callRef ?: live.singleOrNull() ?: return
            val owed = live.remove(ref)
            inboundRefs.remove(ref)
            outboundRefs.remove(ref)
            runByRef.remove(ref)?.let { refByRun.remove(it) }
            mediaByRef.remove(ref)
            lock.notifyAll() // release a createMedia() still waiting for media_url
            if (owed) tracker.onCallState(ref, outcome.toWire(), reason.take(MAX_REASON)) else return
        }
        execute(effects)
    }

    // ── media ────────────────────────────────────────────

    override fun createMedia(callRef: String): CallControlTransport.CallMedia? {
        var found: MediaUrl? = null
        synchronized(lock) {
            val deadline = System.nanoTime() / 1_000_000 + mediaWaitMs  // real time, not the injectable clock
            while (true) {
                val m = mediaByRef[callRef]
                if (m != null) {
                    found = m
                    break
                }
                // Inbound media_url arrives before onMediaReady; only outbound waits for it.
                if (callRef !in outboundRefs || callRef !in live || stopRequested) break
                val remaining = deadline - System.nanoTime() / 1_000_000
                if (remaining <= 0) break
                lock.wait(remaining)
            }
        }
        val media = found ?: run {
            val expired = synchronized(lock) { callRef in live && callRef in outboundRefs && !stopRequested }
            if (expired) {
                uiLog("No media_url for the answered call in time")
                hangup(callRef, "media_timeout")
            }
            return null
        }
        val format = WsAudioFormat.fromWire(media.audio.format)
        if (format == null || media.audio.sampleRate != WsMediaTransport.SAMPLE_RATE) {
            uiLog("Unsupported media audio format")
            hangup(callRef, "unsupported_audio")
            return null
        }
        val transport = mediaFactory.create(media.url, format) { _ -> hangup(callRef, "media_closed") }
        return CallControlTransport.CallMedia(transport, sessionCounter.getAndIncrement())
    }

    // ── tracker effects ──────────────────────────────────

    private fun execute(effects: List<TrackerEffect>) {
        for (effect in effects) {
            when (effect) {
                is TrackerEffect.Send -> {
                    val message = effect.message
                    val ok = link?.send(message) == true
                    if (!ok) {
                        log("send dropped: ${message.javaClass.simpleName}")
                        if (message is WireCallState && message.state.isTerminal) queueTerminal(message)
                    }
                }
                is TrackerEffect.RejectGsmCall -> {
                    val ref = effect.callId
                    synchronized(lock) { live.remove(ref); inboundRefs.remove(ref) }
                    post { listener?.onOfferRejected(ref, "rejected") }
                }
                is TrackerEffect.EndCall -> hangup(effect.callId, effect.reason)
                is TrackerEffect.StartMedia -> onStartMedia(effect)
                is TrackerEffect.StartDial -> onStartDial(effect)
                is TrackerEffect.DialTimedOut -> endDial(effect.runId, "dial_timeout")
                is TrackerEffect.AbortDial -> endDial(effect.runId, "dial_aborted")
            }
        }
    }

    private fun onStartMedia(effect: TrackerEffect.StartMedia) {
        val ref = effect.callId
        val inbound = synchronized(lock) {
            mediaByRef[ref] = effect.media
            lock.notifyAll()
            ref in inboundRefs
        }
        if (inbound) {
            val m = effect.media
            post {
                listener?.onMediaReady(
                    ref,
                    CallControlTransport.MediaReady("format=${m.audio.format} rate=${m.audio.sampleRate}", m.audio.format),
                )
            }
        }
    }

    private fun onStartDial(effect: TrackerEffect.StartDial) {
        if (effect.lineId != lineId) {
            execute(track { tracker.rejectDial(effect.runId, "no_line") })
            return
        }
        val ref = tracker.newCallId()
        synchronized(lock) {
            outboundRefs.add(ref)
            runByRef[ref] = effect.runId
            refByRun[effect.runId] = ref
        }
        post {
            // The ack deadline may have passed while this was queued: don't dial for a dead run.
            if (synchronized(lock) { ref in outboundRefs }) {
                listener?.onDialRequest(CallControlTransport.DialRequest(ref, effect.number, effect.lineId))
            }
        }
    }

    private fun endDial(runId: String, reason: String) {
        val ref = synchronized(lock) {
            refByRun.remove(runId)?.also {
                runByRef.remove(it); outboundRefs.remove(it); live.remove(it)
            }
        } ?: return
        hangup(ref, reason)
    }

    /**
     * Tell the orchestrator the backend ended [ref].  If it ignores the ref as stale it stays
     * live here, so end it ourselves: report it ended and drop it from active_calls.
     */
    private fun hangup(ref: String, reason: String) {
        post {
            listener?.onBackendHangup(ref, reason)
            if (synchronized(lock) { ref in live }) {
                endCall(ref, CallControlTransport.CallState.ENDED, reason)
            }
        }
    }

    /** Run a tracker call under the lock; calls it rejected leave `live` in the same step. */
    private fun track(block: () -> List<TrackerEffect>): List<TrackerEffect> = synchronized(lock) {
        val effects = block()
        for (e in effects) {
            if (e is TrackerEffect.RejectGsmCall) { live.remove(e.callId); inboundRefs.remove(e.callId) }
        }
        effects
    }

    private fun queueTerminal(message: ClientMessage) {
        synchronized(pendingTerminal) {
            if (pendingTerminal.size >= MAX_PENDING_TERMINAL) pendingTerminal.pollFirst()
            pendingTerminal.addLast(message)
        }
    }

    private fun flushTerminal() {
        while (true) {
            val m = synchronized(pendingTerminal) { pendingTerminal.pollFirst() } ?: return
            if (link?.send(m) != true) {
                synchronized(pendingTerminal) { pendingTerminal.addFirst(m) }
                return
            }
        }
    }

    private fun post(task: () -> Unit) {
        try {
            callbackExecutor?.execute {
                try {
                    task()
                } catch (e: Exception) {
                    log("listener error ${e.javaClass.simpleName}")
                }
            }
        } catch (_: RejectedExecutionException) {
        }
    }

    // ── control connection events (scheduler thread) ────

    private inner class ControlListener : GatewayControlListener {
        override fun onConnectionState(state: GatewayConnectionState, detail: String?) {
            when (state) {
                GatewayConnectionState.DISCONNECTED -> {
                    lineAccepted = false
                    if (!stopRequested) {
                        uiLog("Control connection lost${detail?.let { " ($it)" } ?: ""}, reconnecting")
                        val info = describeDisconnect(detail)
                        post {
                            listener?.onConnectionState(CallControlTransport.ConnectionState.DISCONNECTED, info)
                        }
                    }
                }
                GatewayConnectionState.STOPPED -> {
                    lineAccepted = false
                    // The scheduler is shut down: expire pending offers/dials now.
                    execute(track { tracker.tick(Long.MAX_VALUE) })
                    if (!stopRequested) {
                        val info = describeStop(detail)
                        uiLog(info)
                        post { listener?.onConnectionState(CallControlTransport.ConnectionState.FAILED, info) }
                    }
                }
                GatewayConnectionState.CONNECTING,
                GatewayConnectionState.CONNECTED,
                GatewayConnectionState.READY -> Unit // READY is announced after the welcome check
            }
        }

        override fun onWelcome(welcome: Welcome) {
            val ours = welcome.lines.firstOrNull { it.lineId == lineId }
            if (ours == null || !ours.accepted) {
                lineAccepted = false
                val info = describeLineRejected(lineId, ours?.reason)
                uiLog(info)
                post { listener?.onConnectionState(CallControlTransport.ConnectionState.FAILED, info) }
                return
            }
            lineAccepted = true
            flushTerminal()
            uiLog("Gateway connected")
            post { listener?.onConnectionState(CallControlTransport.ConnectionState.CONNECTED, READY_INFO) }
        }

        override fun onDial(dial: Dial) = execute(track { tracker.onDial(dial, clock()) })
        override fun onMediaUrl(media: MediaUrl) = execute(track { tracker.onMediaUrl(media) })
        override fun onRejectIncoming(reject: RejectIncoming) = execute(track { tracker.onRejectIncoming(reject) })
        override fun onHangup(hangup: Hangup) = execute(track { tracker.onHangup(hangup) })

        override fun onError(error: ServerError, fatal: Boolean) {
            uiLog("Server error: ${error.code}")
        }
    }

    companion object {
        private const val TAG = "GatewayCallControl"
        const val READY_INFO = "Gateway connected"
        const val TICK_MS = 250L
        const val MEDIA_WAIT_MS = 10_000L
        const val NUDGE_DEBOUNCE_MS = 3_000L
        private const val MAX_PENDING_TERMINAL = 16
        private const val MAX_REASON = 64
        private val sessionCounter = AtomicInteger(50_000)

        internal fun describeDisconnect(detail: String?): String =
            if (detail == GatewayControlConnection.DETAIL_UNAVAILABLE_OR_AUTH) {
                "SayHi unavailable or token rejected — retrying"
            } else {
                "Gateway disconnected — reconnecting"
            }

        internal fun describeStop(detail: String?): String = when (detail) {
            "auth_failed" -> "Token rejected — check settings"
            "replaced" -> "Replaced by another connection using this token"
            "protocol_unsupported" -> "Gateway protocol not supported by the server"
            else -> "Gateway stopped${detail?.let { ": $it" } ?: ""}"
        }

        internal fun describeLineRejected(lineId: String, reason: String?): String =
            "Line $lineId not accepted by the server${reason?.let { " ($it)" } ?: ""}"

        private fun CallControlTransport.CallState.toWire(): GatewayCallState = when (this) {
            CallControlTransport.CallState.RINGING -> GatewayCallState.RINGING
            CallControlTransport.CallState.ANSWERED -> GatewayCallState.ANSWERED
            CallControlTransport.CallState.BUSY -> GatewayCallState.BUSY
            CallControlTransport.CallState.NO_ANSWER -> GatewayCallState.NO_ANSWER
            CallControlTransport.CallState.FAILED -> GatewayCallState.FAILED
            CallControlTransport.CallState.ENDED -> GatewayCallState.ENDED
        }
    }
}
