package com.callagent.gateway.bridge

import com.callagent.gateway.bridge.CallControlTransport.CallState
import com.callagent.gateway.bridge.CallControlTransport.ConnectionState
import com.callagent.gateway.phonegateway.ActiveCall
import com.callagent.gateway.phonegateway.CallState as WireCallState
import com.callagent.gateway.phonegateway.ClientMessage
import com.callagent.gateway.phonegateway.DialAck
import com.callagent.gateway.phonegateway.DialReject
import com.callagent.gateway.phonegateway.Dial
import com.callagent.gateway.phonegateway.GatewayCallState
import com.callagent.gateway.phonegateway.GatewayCallTracker
import com.callagent.gateway.phonegateway.GatewayCancelable
import com.callagent.gateway.phonegateway.GatewayConnectionState
import com.callagent.gateway.phonegateway.GatewayControlListener
import com.callagent.gateway.phonegateway.GatewayScheduler
import com.callagent.gateway.phonegateway.Hangup
import com.callagent.gateway.phonegateway.HelloLine
import com.callagent.gateway.phonegateway.IncomingCall
import com.callagent.gateway.phonegateway.MediaAudio
import com.callagent.gateway.phonegateway.MediaUrl
import com.callagent.gateway.phonegateway.RejectIncoming
import com.callagent.gateway.phonegateway.Welcome
import com.callagent.gateway.phonegateway.WelcomeLine
import com.callagent.gateway.rtp.MediaTransport
import com.callagent.gateway.rtp.WsAudioFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.ArrayDeque
import java.util.concurrent.Executor

class GatewayCallControlTest {
    private class FakeLink : GatewayLink {
        var ready = false
        var started = false
        var stopped = false
        var reconnects = 0
        val sent = mutableListOf<ClientMessage>()
        override val isReady get() = ready
        override fun start() { started = true }
        override fun stop() { stopped = true }
        override fun reconnectNow() { reconnects++ }
        override fun send(message: ClientMessage): Boolean {
            if (!ready) return false
            sent += message
            return true
        }
    }

    private class FakeScheduler : GatewayScheduler {
        var repeating: Runnable? = null
        override fun post(task: Runnable): Boolean { task.run(); return true }
        override fun schedule(delayMs: Long, task: Runnable) = GatewayCancelable { }
        override fun scheduleRepeating(periodMs: Long, task: Runnable): GatewayCancelable {
            repeating = task
            return GatewayCancelable { }
        }
        override fun shutdown() {}
    }

    private class FakeMedia : MediaTransport {
        override val captureSampleRate = 8000
        override val playbackSampleRate = 8000
        override val txFrameCount = 0L
        override val rxFrameCount = 0L
        override val firstRxInfo = ""
        override val firstTxInfo = ""
        override val lastReceivedTimeMs = 0L
        override val playbackQueueSize = 0
        override val startError: String? = null
        override var captureLevels: (() -> Pair<Int, Int>)? = null
        override fun start() = true
        override fun beginMedia(isActive: () -> Boolean) = true
        override fun stop() {}
        override fun sendPcmFrame(pcm: ByteArray, length: Int, sampleRate: Int) {}
        override fun sendSilence(durationMs: Long, isActive: () -> Boolean) {}
        override fun pollPlaybackPcm(timeoutMs: Long): ByteArray? = null
        override fun trimPlaybackQueue(max: Int) {}
    }

    private class Events : CallControlTransport.Listener {
        val connection = mutableListOf<Pair<ConnectionState, String>>()
        val rejected = mutableListOf<Pair<String, String>>()
        val mediaReady = mutableListOf<String>()
        val dials = mutableListOf<CallControlTransport.DialRequest>()
        val hangups = mutableListOf<Pair<String, String>>()
        override fun onConnectionState(state: ConnectionState, info: String) { connection += state to info }
        override fun onOfferRejected(callRef: String, reason: String) { rejected += callRef to reason }
        override fun onMediaReady(callRef: String, media: CallControlTransport.MediaReady) { mediaReady += callRef }
        override fun onDialRequest(request: CallControlTransport.DialRequest) { dials += request }
        override fun onBackendHangup(callRef: String, reason: String) { hangups += callRef to reason }
    }

    private class Harness(executor: Executor = Executor { it.run() }) {
        val link = FakeLink()
        val scheduler = FakeScheduler()
        val events = Events()
        var now = 0L
        val mediaUrls = mutableListOf<String>()
        val mediaClosedCallbacks = mutableListOf<(String) -> Unit>()
        lateinit var control: GatewayControlListener
        val cc = GatewayCallControl(
            lineId = "sim1",
            lineNumber = "+15551234567",
            linkFactory = GatewayLinkFactory { _, _, listener, _ ->
                control = listener
                link
            },
            mediaFactory = GatewayMediaFactory { url, _, onClosed ->
                mediaUrls += url
                mediaClosedCallbacks += onClosed
                FakeMedia()
            },
            tracker = GatewayCallTracker(bootMs = 1L),
            newScheduler = { scheduler },
            callbackExecutorOverride = executor,
            clock = { now },
            mediaWaitMs = 50,
            log = {},
        ).also { it.listener = events }

        fun startReady() {
            cc.start()
            link.ready = true
            control.onConnectionState(GatewayConnectionState.READY, null)
            control.onWelcome(Welcome(1, emptyList(), null, null, null, listOf(WelcomeLine("sim1", true))))
        }

        fun media(runId: String, callId: String, format: String = "pcm16") =
            MediaUrl(runId, callId, "wss://media.example/secret-token", MediaAudio(format, 8000, 20))

        fun tick() = scheduler.repeating!!.run()
    }

    @Test
    fun inboundAcceptedMediaThenEnd() {
        val h = Harness()
        h.startReady()
        assertTrue(h.cc.isReady)
        assertEquals(listOf(ConnectionState.CONNECTED to "Gateway connected"), h.events.connection)

        h.cc.offerIncomingCall(CallControlTransport.IncomingOffer("c-1", "+15559990000"))
        assertEquals(IncomingCall("c-1", "sim1", "+15559990000", null), h.link.sent.single())

        h.control.onMediaUrl(h.media("run-7", "c-1"))
        assertEquals(listOf("c-1"), h.events.mediaReady)

        val media = h.cc.createMedia("c-1")
        assertNotNull(media)
        assertTrue(media!!.sessionId >= 50_000)
        assertEquals(listOf("wss://media.example/secret-token"), h.mediaUrls)

        h.cc.endCall("c-1", CallState.ENDED, "GSM call ended")
        val last = h.link.sent.last() as WireCallState
        assertEquals("c-1", last.callId)
        assertEquals(GatewayCallState.ENDED, last.state)
        assertEquals("run-7", last.runId)
    }

    @Test
    fun inboundRejectedByServer() {
        val h = Harness()
        h.startReady()
        h.cc.offerIncomingCall(CallControlTransport.IncomingOffer("c-2", "+1555"))

        h.control.onRejectIncoming(RejectIncoming("c-2", "no_workflow"))

        assertEquals(listOf("c-2"), h.events.rejected.map { it.first })
        // The tracker already forgot the call: tearing down later sends nothing more.
        val sentBefore = h.link.sent.size
        h.cc.endCall("c-2", CallState.ENDED, "Backend rejected call")
        assertEquals(sentBefore, h.link.sent.size)
    }

    @Test
    fun inboundWhileNotReadyIsRejectedAtOnce() {
        val h = Harness()
        h.cc.start() // no welcome yet

        h.cc.offerIncomingCall(CallControlTransport.IncomingOffer("c-3", "+1555"))

        assertEquals(listOf("c-3" to "not_ready"), h.events.rejected)
        assertTrue(h.link.sent.isEmpty())
    }

    @Test
    fun inboundTimeoutRejectsAndReportsFailed() {
        val h = Harness()
        h.startReady()
        h.cc.offerIncomingCall(CallControlTransport.IncomingOffer("c-4", "+1555"))

        h.now = GatewayCallTracker.INBOUND_TIMEOUT_MS
        h.tick()

        assertEquals(listOf("c-4"), h.events.rejected.map { it.first })
        val failed = h.link.sent.last() as WireCallState
        assertEquals(GatewayCallState.FAILED, failed.state)
        assertEquals("timeout", failed.reason)
    }

    @Test
    fun outboundDialAckRingingAnsweredThenMedia() {
        val h = Harness()
        h.startReady()

        h.control.onDial(Dial("run-9", "sim1", "+15557770000"))
        val request = h.events.dials.single()
        assertEquals("+15557770000", request.number)

        h.cc.acceptDial(request.callRef)
        assertEquals(DialAck("run-9", request.callRef), h.link.sent.last())

        h.cc.reportCallState(request.callRef, CallState.RINGING)
        h.cc.reportCallState(request.callRef, CallState.ANSWERED)
        val states = h.link.sent.filterIsInstance<WireCallState>().map { it.state }
        assertEquals(listOf(GatewayCallState.RINGING, GatewayCallState.ANSWERED), states)

        h.control.onMediaUrl(h.media("run-9", request.callRef, "ulaw"))
        assertTrue(h.events.mediaReady.isEmpty()) // outbound: no onMediaReady, createMedia hands it over
        assertNotNull(h.cc.createMedia(request.callRef))
    }

    @Test
    fun outboundCreateMediaGivesUpWhenNoMediaUrlArrives() {
        val h = Harness()
        h.startReady()
        h.control.onDial(Dial("run-10", "sim1", "+1555"))
        val ref = h.events.dials.single().callRef
        h.cc.acceptDial(ref)

        assertNull(h.cc.createMedia(ref)) // mediaWaitMs = 50 ms, real wait
    }

    @Test
    fun outboundForOtherLineIsRejectedNoLine() {
        val h = Harness()
        h.startReady()

        h.control.onDial(Dial("run-11", "sim2", "+1555"))

        assertTrue(h.events.dials.isEmpty())
        assertEquals(DialReject("run-11", "no_line"), h.link.sent.last())
    }

    @Test
    fun dialAbortedByServerBeforeAck() {
        val h = Harness()
        h.startReady()
        h.control.onDial(Dial("run-12", "sim1", "+1555"))
        val ref = h.events.dials.single().callRef

        h.control.onHangup(Hangup("run-12", null))

        assertEquals(listOf(ref to "dial_aborted"), h.events.hangups)
    }

    @Test
    fun dialAckDeadlineMissedCancelsTheGsmDial() {
        val h = Harness()
        h.startReady()
        h.control.onDial(Dial("run-13", "sim1", "+1555"))
        val ref = h.events.dials.single().callRef

        h.now = GatewayCallTracker.DIAL_ACK_DEADLINE_MS
        h.tick()

        assertEquals(DialReject("run-13", "not_ready"), h.link.sent.last())
        assertEquals(listOf(ref to "dial_timeout"), h.events.hangups)
        h.cc.acceptDial(ref) // too late: nothing is sent
        assertFalse(h.link.sent.any { it is DialAck })
    }

    @Test
    fun mediaSocketClosedHangsUpTheGsmCall() {
        val h = Harness()
        h.startReady()
        h.cc.offerIncomingCall(CallControlTransport.IncomingOffer("c-5", "+1555"))
        h.control.onMediaUrl(h.media("run-14", "c-5"))
        h.cc.createMedia("c-5")

        h.mediaClosedCallbacks.single().invoke("media_closed_1006")

        assertEquals(listOf("c-5" to "media_closed"), h.events.hangups)
    }

    @Test
    fun serverHangupIsForwardedAndThenReportedEnded() {
        val h = Harness()
        h.startReady()
        h.cc.offerIncomingCall(CallControlTransport.IncomingOffer("c-6", "+1555"))
        h.control.onMediaUrl(h.media("run-15", "c-6"))

        h.control.onHangup(Hangup("run-15", "c-6"))
        assertEquals(listOf("c-6" to "server_hangup"), h.events.hangups)

        h.cc.endCall("c-6", CallState.ENDED, "server_hangup")
        assertEquals(GatewayCallState.ENDED, (h.link.sent.last() as WireCallState).state)
    }

    @Test
    fun authFailureBecomesFailedWithUserFacingText() {
        val h = Harness()
        h.cc.start()

        h.control.onConnectionState(GatewayConnectionState.STOPPED, "auth_failed")

        assertEquals(
            listOf(ConnectionState.FAILED to "Token rejected — check settings"),
            h.events.connection,
        )
        assertFalse(h.cc.isReady)
    }

    @Test
    fun localStopDoesNotReportFailure() {
        val h = Harness()
        h.startReady()
        h.events.connection.clear()

        h.cc.stop()
        h.control.onConnectionState(GatewayConnectionState.STOPPED, "stopped")

        assertTrue(h.events.connection.isEmpty())
        assertTrue(h.link.stopped)
    }

    @Test
    fun lineRejectedInWelcomeIsFailed() {
        val h = Harness()
        h.cc.start()
        h.link.ready = true

        h.control.onWelcome(
            Welcome(1, emptyList(), null, null, null, listOf(WelcomeLine("sim1", false, "unknown_line"))),
        )

        assertFalse(h.cc.isReady)
        assertEquals(ConnectionState.FAILED, h.events.connection.single().first)
        assertTrue(h.events.connection.single().second.contains("unknown_line"))
    }

    @Test
    fun disconnectIsReportedAsDisconnectedNotFailed() {
        val h = Harness()
        h.startReady()
        h.events.connection.clear()

        h.control.onConnectionState(GatewayConnectionState.DISCONNECTED, "closed 1006")

        assertEquals(ConnectionState.DISCONNECTED, h.events.connection.single().first)
        assertFalse(h.cc.isReady)
    }

    @Test
    fun helloLinesComeFromSettings() {
        var lines: (() -> List<HelloLine>)? = null
        var active: (() -> List<ActiveCall>)? = null
        val cc = GatewayCallControl(
            lineId = "simX",
            lineNumber = null,
            linkFactory = GatewayLinkFactory { l, a, _, _ -> lines = l; active = a; FakeLink() },
            newScheduler = { FakeScheduler() },
            callbackExecutorOverride = Executor { it.run() },
            log = {},
        )
        cc.start()

        assertEquals(listOf(HelloLine("simX", null)), lines!!())
        assertEquals(emptyList<ActiveCall>(), active!!())
    }

    @Test
    fun outboundMediaUrlNeverArrivingHangsUpTheGsmCall() {
        val h = Harness()
        h.startReady()
        h.control.onDial(Dial("run-20", "sim1", "+1555"))
        val ref = h.events.dials.single().callRef
        h.cc.acceptDial(ref)
        h.cc.reportCallState(ref, CallState.ANSWERED)

        assertNull(h.cc.createMedia(ref))

        assertEquals(listOf(ref to "media_timeout"), h.events.hangups)
        // The orchestrator ignored nothing here, but the call must not stay live either way.
        assertEquals(GatewayCallState.ENDED, (h.link.sent.last() as WireCallState).state)
    }

    @Test
    fun deadlineMissedWhileDialRequestIsQueuedNeverDials() {
        val queue = ArrayDeque<Runnable>()
        val h = Harness(executor = Executor { queue.add(it) })
        h.startReady()
        queue.forEach { it.run() }; queue.clear() // connection events

        h.control.onDial(Dial("run-21", "sim1", "+1555"))
        h.now = GatewayCallTracker.DIAL_ACK_DEADLINE_MS
        h.tick()
        queue.forEach { it.run() }; queue.clear()

        assertTrue(h.events.dials.isEmpty())
        assertEquals(DialReject("run-21", "not_ready"), h.link.sent.last())
    }

    @Test
    fun hangupIgnoredByTheOrchestratorStillForgetsTheCall() {
        // The test listener ignores onBackendHangup (a stale ref), like the orchestrator would.
        val h = Harness()
        h.startReady()
        h.cc.offerIncomingCall(CallControlTransport.IncomingOffer("c-8", "+1555"))
        h.control.onMediaUrl(h.media("run-22", "c-8"))

        h.control.onHangup(Hangup("run-22", "c-8"))

        assertEquals(listOf("c-8" to "server_hangup"), h.events.hangups)
        assertEquals(GatewayCallState.ENDED, (h.link.sent.last() as WireCallState).state)
    }

    @Test
    fun terminalStateSentWhileDisconnectedIsFlushedAfterTheNextWelcome() {
        val h = Harness()
        h.startReady()
        h.cc.offerIncomingCall(CallControlTransport.IncomingOffer("c-9", "+1555"))
        h.control.onMediaUrl(h.media("run-23", "c-9"))
        h.link.ready = false
        h.control.onConnectionState(GatewayConnectionState.DISCONNECTED, "closed 1006")

        h.cc.endCall("c-9", CallState.ENDED, "GSM call ended")
        val before = h.link.sent.size

        h.link.ready = true
        h.control.onWelcome(Welcome(1, emptyList(), null, null, null, listOf(WelcomeLine("sim1", true))))

        assertEquals(before + 1, h.link.sent.size)
        assertEquals(GatewayCallState.ENDED, (h.link.sent.last() as WireCallState).state)
    }

    @Test
    fun networkAvailableReconnectsOnlyWhenNotReadyAndDebounced() {
        val h = Harness()
        h.cc.start() // not ready yet
        h.cc.onNetworkAvailable()
        h.cc.onNetworkAvailable()
        assertEquals(1, h.link.reconnects)

        h.now = GatewayCallControl.NUDGE_DEBOUNCE_MS
        h.cc.onNetworkAvailable()
        assertEquals(2, h.link.reconnects)

        h.link.ready = true
        h.control.onWelcome(Welcome(1, emptyList(), null, null, null, listOf(WelcomeLine("sim1", true))))
        h.now += GatewayCallControl.NUDGE_DEBOUNCE_MS
        h.cc.onNetworkAvailable()
        assertEquals(2, h.link.reconnects)
    }

    @Test
    fun startFailureShutsDownSchedulerAndAllowsRetry() {
        var shutdowns = 0
        val scheduler = object : GatewayScheduler {
            override fun post(task: Runnable) = true
            override fun schedule(delayMs: Long, task: Runnable) = GatewayCancelable { }
            override fun scheduleRepeating(periodMs: Long, task: Runnable) = GatewayCancelable { }
            override fun shutdown() { shutdowns++ }
        }
        val cc = GatewayCallControl(
            lineId = "sim1", lineNumber = null,
            linkFactory = GatewayLinkFactory { _, _, _, _ -> throw IllegalArgumentException("bad url") },
            newScheduler = { scheduler },
            log = {},
        )

        try {
            cc.start()
            org.junit.Assert.fail("expected exception")
        } catch (e: IllegalArgumentException) {
            // expected
        }

        assertEquals(1, shutdowns)
        assertFalse(cc.isReady)
    }

    @Test
    fun disconnectTextsDistinguishAmbiguous503() {
        assertEquals(
            "SayHi unavailable or token rejected — retrying",
            GatewayCallControl.describeDisconnect("unavailable_or_auth"),
        )
        assertEquals("Gateway disconnected — reconnecting", GatewayCallControl.describeDisconnect("dead"))
        assertEquals("Gateway disconnected — reconnecting", GatewayCallControl.describeDisconnect(null))
    }

    @Test
    fun stopTextsAreUserFacing() {
        assertEquals("Token rejected — check settings", GatewayCallControl.describeStop("auth_failed"))
        assertTrue(GatewayCallControl.describeStop("replaced").startsWith("Replaced"))
        assertTrue(GatewayCallControl.describeStop("protocol_unsupported").contains("protocol"))
    }

}
