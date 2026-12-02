package com.callagent.gateway.phonegateway

import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class GatewayControlConnectionTest {
    private class FakeSocket(private val req: Request) : WebSocket {
        val sent = mutableListOf<String>()
        var closeCode: Int? = null
        var cancelled = false
        override fun request() = req
        override fun queueSize() = 0L
        override fun send(text: String): Boolean {
            sent += text
            return true
        }
        override fun send(bytes: ByteString) = false
        override fun close(code: Int, reason: String?): Boolean {
            closeCode = code
            return true
        }
        override fun cancel() {
            cancelled = true
        }
    }

    private class ManualScheduler : GatewayScheduler {
        class Task(var due: Long, val period: Long?, val run: Runnable) {
            var cancelled = false
        }

        var now = 0L
        var down = false
        private val tasks = mutableListOf<Task>()

        override fun post(task: Runnable): Boolean {
            if (down) return false
            task.run()
            return true
        }
        override fun schedule(delayMs: Long, task: Runnable) = add(Task(now + delayMs, null, task))
        override fun scheduleRepeating(periodMs: Long, task: Runnable) = add(Task(now + periodMs, periodMs, task))
        override fun shutdown() {
            down = true
        }

        private fun add(t: Task): GatewayCancelable {
            tasks += t
            return GatewayCancelable { t.cancelled = true }
        }

        fun advance(ms: Long) {
            val end = now + ms
            while (true) {
                val next = tasks.filter { !it.cancelled && it.due <= end }.minByOrNull { it.due } ?: break
                now = maxOf(now, next.due)
                if (next.period != null) next.due += next.period else tasks.remove(next)
                if (!down) next.run.run()
            }
            now = end
        }
    }

    private class Recorder : GatewayControlListener {
        val states = mutableListOf<Pair<GatewayConnectionState, String?>>()
        val errors = mutableListOf<Pair<ServerError, Boolean>>()
        override fun onConnectionState(state: GatewayConnectionState, detail: String?) {
            states += state to detail
        }
        override fun onWelcome(welcome: Welcome) {}
        override fun onDial(dial: Dial) {}
        override fun onMediaUrl(media: MediaUrl) {}
        override fun onRejectIncoming(reject: RejectIncoming) {}
        override fun onHangup(hangup: Hangup) {}
        override fun onError(error: ServerError, fatal: Boolean) {
            errors += error to fatal
        }
    }

    private class Env {
        val sched = ManualScheduler()
        val rec = Recorder()
        var throwLines = false
        var random = 0.5 // no jitter
        val sockets = mutableListOf<FakeSocket>()
        val listeners = mutableListOf<WebSocketListener>()
        val conn = GatewayControlConnection(
            config = GatewayControlConfig(
                url = "wss://example.invalid/api/v1/telephony/ws/gateway/control",
                token = "SECRET-TOKEN",
                client = ClientInfo("gw", "1.0.0"),
                lines = { if (throwLines) throw IllegalStateException("x") else listOf(HelloLine("sim1")) },
                activeCalls = { listOf(ActiveCall("c-1", "9")) },
            ),
            listener = rec,
            socketFactory = { r, l ->
                FakeSocket(r).also { sockets += it; listeners += l }
            },
            clock = { sched.now },
            scheduler = sched,
            backoff = GatewayBackoff(random = { random }),
            log = {},
        )
        val last get() = sockets.last()
        val lastListener get() = listeners.last()
        val state get() = conn.state

        fun response(code: Int) = Response.Builder()
            .request(last.request())
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("m")
            .build()

        fun open() = lastListener.onOpen(last, response(101))
        fun server(m: ServerMessage) = lastListener.onMessage(last, GatewayProtocol.encode(m))
        fun welcome(protocol: Int = 1) = server(Welcome(protocol, emptyList(), null, null, null, emptyList()))
    }

    @Test
    fun sendsHelloOnOpenWithTokenHeaderAndNoAuthorization() {
        val e = Env()
        e.conn.start()
        val req = e.last.request()
        assertEquals("SECRET-TOKEN", req.header("X-Gateway-Token"))
        assertNull(req.header("Authorization"))

        e.open()
        val hello = (GatewayProtocol.decodeClient(e.last.sent[0]) as ParseResult.Ok<*>).message as Hello
        assertEquals(listOf(HelloLine("sim1")), hello.lines)
        assertEquals(listOf(ActiveCall("c-1", "9")), hello.activeCalls)
        assertEquals(GatewayConnectionState.CONNECTED, e.state)
    }

    @Test
    fun sendIsGatedUntilWelcome() {
        val e = Env()
        e.conn.start()
        e.open()
        assertFalse(e.conn.send(IncomingCall("c-2", "sim1", "+1")))
        e.welcome()
        assertEquals(GatewayConnectionState.READY, e.state)
        assertTrue(e.conn.send(IncomingCall("c-2", "sim1", "+1")))
    }

    @Test
    fun answersServerPingAndPingsEveryFifteenSeconds() {
        val e = Env()
        e.conn.start()
        e.open()
        e.welcome()
        e.server(Ping)
        assertEquals("""{"type":"pong"}""", e.last.sent.last())

        e.sched.advance(15_000)
        assertTrue(e.last.sent.any { it == """{"type":"ping"}""" })
    }

    @Test
    fun deadAfterFortyFiveSecondsThenReconnectsWithBackoff() {
        val e = Env()
        e.conn.start()
        e.open()
        e.welcome()
        e.sched.advance(45_000)
        assertTrue(e.sockets[0].cancelled)
        assertEquals(GatewayConnectionState.DISCONNECTED, e.state)
        assertEquals(1, e.sockets.size)

        e.sched.advance(999)
        assertEquals(1, e.sockets.size)
        e.sched.advance(1)
        assertEquals(2, e.sockets.size) // first backoff step: 1 s
    }

    @Test
    fun reconnectNowReplacesTheSocketAtOnceAndResetsBackoff() {
        val e = Env()
        e.conn.start()
        e.open()
        e.welcome()
        val oldListener = e.lastListener
        val oldSocket = e.last

        e.conn.reconnectNow()

        assertTrue(oldSocket.cancelled)
        assertEquals(2, e.sockets.size)
        assertEquals(GatewayConnectionState.CONNECTING, e.state)
        // Late callbacks from the dropped socket do not disturb the new attempt.
        oldListener.onClosed(oldSocket, 1006, "late")
        assertEquals(GatewayConnectionState.CONNECTING, e.state)
        assertEquals(2, e.sockets.size)
    }

    @Test
    fun reconnectNowIsNoOpWhileConnectingBeforeStartAndAfterStop() {
        val e = Env()
        e.conn.reconnectNow() // before start
        assertEquals(0, e.sockets.size)

        e.conn.start() // CONNECTING
        e.conn.reconnectNow()
        assertEquals(1, e.sockets.size)

        e.open()
        e.welcome()
        e.conn.stop()
        e.conn.reconnectNow()
        assertEquals(1, e.sockets.size)
        assertEquals(GatewayConnectionState.STOPPED, e.state)
    }

    @Test
    fun staleCallbacksFromOldSocketAreIgnored() {
        val e = Env()
        e.conn.start()
        e.open()
        e.welcome()
        val old = e.lastListener
        val oldSocket = e.last
        e.sched.advance(45_000)
        e.sched.advance(1_000)
        val before = e.rec.states.size
        old.onClosed(oldSocket, 1006, "late")
        assertEquals(before, e.rec.states.size)
    }

    @Test
    fun handshakeTimeoutCancelsAndReconnects() {
        val e = Env()
        e.conn.start()
        e.sched.advance(15_000)
        assertTrue(e.sockets[0].cancelled)
        e.sched.advance(1_000)
        assertEquals(2, e.sockets.size)
    }

    @Test
    fun noWelcomeWithin15sReconnectsEvenIfPingsArrive() {
        val e = Env()
        e.conn.start()
        e.open()
        e.sched.advance(14_000)
        e.server(Ping) // liveness only, not a welcome
        e.sched.advance(1_000)
        assertTrue(e.sockets[0].cancelled)
        assertEquals(GatewayConnectionState.DISCONNECTED, e.state)
        e.sched.advance(1_000)
        assertEquals(2, e.sockets.size)
    }

    @Test
    fun throwingLinesCallbackStillReconnectsWithBackoff() {
        val e = Env()
        e.throwLines = true
        e.conn.start()
        e.open()
        assertEquals(GatewayConnectionState.DISCONNECTED, e.state)
        assertTrue(e.sockets[0].cancelled)
        e.throwLines = false
        e.sched.advance(1_000)
        assertEquals(2, e.sockets.size)
    }

    @Test
    fun closeCode4409IsTerminalReplaced() {
        val e = Env()
        e.conn.start()
        e.open()
        e.lastListener.onClosed(e.last, 4409, "replaced")
        assertEquals(GatewayConnectionState.STOPPED, e.state)
        assertEquals(GatewayConnectionState.STOPPED to "replaced", e.rec.states.last())
        e.sched.advance(120_000)
        assertEquals(1, e.sockets.size)
    }

    private fun Env.lastDetail() = rec.states.last().second

    @Test
    fun handshake401And403AreRetriedNotTerminal() {
        for (code in listOf(401, 403, 404, 502, 503)) {
            val e = Env()
            e.conn.start()
            e.lastListener.onFailure(e.last, IOException("x"), e.response(code))
            assertEquals(GatewayConnectionState.DISCONNECTED, e.state)
            assertEquals("Connecting… (attempt 1, last error: HTTP $code)", e.lastDetail())
            e.sched.advance(1_000)
            assertEquals(2, e.sockets.size)
        }
    }

    @Test
    fun closeCode1001Reconnects() {
        val e = Env()
        e.conn.start()
        e.open()
        e.welcome()
        e.lastListener.onClosing(e.last, 1001, "going away")
        assertEquals(GatewayConnectionState.DISCONNECTED, e.state)
        assertEquals("Connecting… (attempt 1, last error: close 1001)", e.lastDetail())
        e.sched.advance(1_000)
        assertEquals(2, e.sockets.size)
    }

    @Test
    fun repeatedFailuresFollowBackoffForever() {
        val e = Env()
        e.conn.start()
        e.lastListener.onFailure(e.last, IOException("x"), e.response(503))
        for (delay in listOf(1_000L, 2_000L, 5_000L, 10_000L, 30_000L, 60_000L, 60_000L, 60_000L)) {
            val n = e.sockets.size
            e.sched.advance(delay - 1)
            assertEquals(n, e.sockets.size)
            e.sched.advance(1)
            assertEquals(n + 1, e.sockets.size)
            e.lastListener.onFailure(e.last, IOException("x"), e.response(503))
            assertEquals(GatewayConnectionState.DISCONNECTED, e.state)
        }
        assertEquals("Connecting… (attempt 9, last error: HTTP 503)", e.lastDetail())
    }

    @Test
    fun welcomeResetsBackoffAndAttemptCount() {
        val e = Env()
        e.conn.start()
        e.lastListener.onFailure(e.last, IOException("x"), e.response(403))
        e.sched.advance(1_000)
        e.lastListener.onFailure(e.last, IOException("x"), e.response(403))
        e.sched.advance(2_000)
        e.open()
        e.welcome()
        e.lastListener.onClosed(e.last, 1006, "gone")
        assertEquals("Connecting… (attempt 1, last error: close 1006)", e.lastDetail())
        val n = e.sockets.size
        e.sched.advance(1_000) // back to the first step
        assertEquals(n + 1, e.sockets.size)
    }

    @Test
    fun jitterStaysWithinTwentyPercent() {
        assertEquals(800L, GatewayBackoff(random = { 0.0 }).nextDelayMs())
        assertEquals(1_000L, GatewayBackoff(random = { 0.5 }).nextDelayMs())
        assertEquals(1_200L, GatewayBackoff(random = { 1.0 }).nextDelayMs())
        val b = GatewayBackoff()
        repeat(50) {
            val d = b.nextDelayMs()
            assertTrue(d in 800L..72_000L)
        }
    }

    @Test
    fun errorLabelsAreShortAndSafe() {
        val l = GatewayControlConnection.Companion::errorLabel
        assertEquals("HTTP 403", l(IOException("wss://secret/TOKEN"), 403))
        assertEquals("DNS", l(java.net.UnknownHostException("secret-host"), 0))
        assertEquals("TLS", l(javax.net.ssl.SSLException("secret"), 0))
        assertEquals("timeout", l(java.net.SocketTimeoutException("secret"), 0))
        assertEquals("network", l(IOException("secret"), 0))
    }

    @Test
    fun noWelcomeIsReportedAsLastError() {
        val e = Env()
        e.conn.start()
        e.open()
        e.sched.advance(15_000)
        assertEquals("Connecting… (attempt 1, last error: no welcome)", e.lastDetail())
    }

    @Test
    fun outageSequenceRecoversToReady() {
        val e = Env()
        e.conn.start()
        e.open()
        e.welcome()
        assertEquals(GatewayConnectionState.READY, e.state)

        e.lastListener.onClosing(e.last, 1001, "going away") // runtime drained
        for (delay in listOf(1_000L, 2_000L, 5_000L)) {
            e.sched.advance(delay)
            e.lastListener.onFailure(e.last, IOException("x"), e.response(403))
        }
        assertEquals("Connecting… (attempt 4, last error: HTTP 403)", e.lastDetail())
        e.sched.advance(10_000)
        assertEquals(5, e.sockets.size)
        e.open()
        e.welcome()
        assertEquals(GatewayConnectionState.READY, e.state)
        assertTrue(e.conn.send(Ping))
    }

    @Test
    fun closeCode4401IsTerminalAuthFailed() {
        val e = Env()
        e.conn.start()
        e.open()
        e.lastListener.onClosing(e.last, 4401, "bad token")
        assertEquals(GatewayConnectionState.STOPPED to "auth_failed", e.rec.states.last())
    }

    @Test
    fun otherFailuresReconnect() {
        val e = Env()
        e.conn.start()
        e.lastListener.onFailure(e.last, IOException("x"), null)
        e.sched.advance(1_000)
        assertEquals(2, e.sockets.size)
    }

    @Test
    fun protocolUnsupportedIsSurfacedAndRetried() {
        val e = Env()
        e.conn.start()
        e.open()
        e.server(ServerError("protocol_unsupported", "nope"))
        assertEquals(GatewayConnectionState.DISCONNECTED, e.state)
        assertEquals(listOf(ServerError("protocol_unsupported", "nope") to false), e.rec.errors)
        assertEquals("Connecting… (attempt 1, last error: protocol_unsupported)", e.lastDetail())
        e.sched.advance(1_000)
        assertEquals(2, e.sockets.size)
    }

    @Test
    fun welcomeWithOtherProtocolIsRetried() {
        val e = Env()
        e.conn.start()
        e.open()
        e.welcome(protocol = 2)
        assertEquals(GatewayConnectionState.DISCONNECTED, e.state)
        e.sched.advance(1_000)
        assertEquals(2, e.sockets.size)
    }

    @Test
    fun nonFatalServerErrorKeepsConnection() {
        val e = Env()
        e.conn.start()
        e.open()
        e.welcome()
        e.server(ServerError("bad_message", null))
        assertEquals(GatewayConnectionState.READY, e.state)
        assertFalse(e.rec.errors.single().second)
    }

    @Test
    fun doubleStopAndStopAfterTerminalAreSafe() {
        val e = Env()
        e.conn.start()
        e.open()
        e.conn.stop()
        e.conn.stop()
        assertEquals(GatewayConnectionState.STOPPED to "stopped", e.rec.states.last())
        assertEquals(1000, e.last.closeCode)

        val f = Env()
        f.conn.start()
        f.open()
        f.lastListener.onClosing(f.last, 4401, "bad token")
        f.conn.stop()
        f.conn.stop()
        assertEquals(GatewayConnectionState.STOPPED, f.state)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidUrlUpFront() {
        GatewayControlConnection(
            config = GatewayControlConfig("https://example.invalid/x", "t", ClientInfo("g", "1"), { emptyList() }, { emptyList() }),
            listener = Recorder(),
            scheduler = ManualScheduler(),
            log = {},
        )
    }
}
