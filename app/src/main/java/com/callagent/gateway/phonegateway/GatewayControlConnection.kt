package com.callagent.gateway.phonegateway

import android.util.Log
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.InterruptedIOException
import java.net.URI
import java.net.URISyntaxException
import java.net.UnknownHostException
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLException

enum class GatewayConnectionState {
    /** Not connected; a reconnect is scheduled. */
    DISCONNECTED,
    CONNECTING,

    /** Socket open, hello sent, waiting for welcome. */
    CONNECTED,

    /** Welcome received; [GatewayControlConnection.send] works. */
    READY,

    /**
     * Terminal, no more reconnects.  Detail is one of: "stopped", "replaced" (close code 4409)
     * or "auth_failed" (close code 4401 only).  Everything else is retried forever.
     */
    STOPPED,
}

/**
 * Callbacks run on the connection's single scheduler thread, in order.  Do not block in them.
 * Exceptions thrown by a listener are caught and logged.
 */
interface GatewayControlListener {
    fun onConnectionState(state: GatewayConnectionState, detail: String?)
    fun onWelcome(welcome: Welcome)
    fun onDial(dial: Dial)
    fun onMediaUrl(media: MediaUrl)
    fun onRejectIncoming(reject: RejectIncoming)
    fun onHangup(hangup: Hangup)

    /** Server `error`.  [fatal] is always false now: even protocol_unsupported is retried with backoff. */
    fun onError(error: ServerError, fatal: Boolean)
}

data class GatewayControlConfig(
    /** ws:// or wss:// .../api/v1/telephony/ws/gateway/control */
    val url: String,
    /** Device token; sent only as `X-Gateway-Token`, never logged. */
    val token: String,
    val client: ClientInfo,
    val lines: () -> List<HelloLine>,
    val activeCalls: () -> List<ActiveCall>,
)

fun interface GatewayCancelable {
    fun cancel()
}

/** Single-threaded task runner used by [GatewayControlConnection]; a manual one makes tests deterministic. */
interface GatewayScheduler {
    /** Run [task] on the scheduler thread.  Returns false (and drops it) once shut down. */
    fun post(task: Runnable): Boolean
    fun schedule(delayMs: Long, task: Runnable): GatewayCancelable
    fun scheduleRepeating(periodMs: Long, task: Runnable): GatewayCancelable
    fun shutdown()
}

class ExecutorGatewayScheduler(
    private val executor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "gateway-control").apply { isDaemon = true }
    },
) : GatewayScheduler {
    override fun post(task: Runnable): Boolean = try {
        executor.execute(task)
        true
    } catch (_: RejectedExecutionException) {
        false
    }

    override fun schedule(delayMs: Long, task: Runnable): GatewayCancelable =
        cancelable(try {
            executor.schedule(task, delayMs, TimeUnit.MILLISECONDS)
        } catch (_: RejectedExecutionException) {
            null
        })

    override fun scheduleRepeating(periodMs: Long, task: Runnable): GatewayCancelable =
        cancelable(try {
            executor.scheduleWithFixedDelay(task, periodMs, periodMs, TimeUnit.MILLISECONDS)
        } catch (_: RejectedExecutionException) {
            null
        })

    override fun shutdown() = executor.shutdown()

    private fun cancelable(f: ScheduledFuture<*>?) = GatewayCancelable { f?.cancel(false) }
}

/**
 * Control socket for Phone Gateway protocol 1 (docs/phone-gateway/plan-v4.2.md): hello on open,
 * JSON heartbeat, dead-connection detection, reconnect with backoff, handshake watchdog.
 *
 * Terminal ([GatewayConnectionState.STOPPED]): [stop], close code 4409 ("replaced", so two
 * instances sharing a token do not ping-pong), or close code 4401 ("auth_failed", the only
 * token verdict).  Everything else is retried with backoff forever (plan v4.4 item I): any HTTP
 * status at the handshake (the router answers 403/503 while a runtime restarts), DNS/TLS/timeout
 * errors, other close codes, a missing welcome, protocol_unsupported, or a welcome with another
 * protocol version.  While retrying, the DISCONNECTED/CONNECTING detail reads
 * "Connecting… (attempt N, last error: X)", X being a short safe label.  The instance is single-use:
 * after STOPPED (for example once settings change) create a new one.  [stop] is idempotent and
 * safe after any terminal state.
 *
 * [send] is thread-safe and returns false unless the state is READY.  Never logs the token or URL.
 * [clock] must be monotonic (default: nanoTime based).
 */
class GatewayControlConnection(
    private val config: GatewayControlConfig,
    private val listener: GatewayControlListener,
    private val socketFactory: (Request, WebSocketListener) -> WebSocket =
        { r, l -> GatewayHttp.client.newWebSocket(r, l) },
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val scheduler: GatewayScheduler = ExecutorGatewayScheduler(),
    private val backoff: GatewayBackoff = GatewayBackoff(),
    private val heartbeat: GatewayHeartbeat = GatewayHeartbeat(),
    private val log: (String) -> Unit = { Log.i(TAG, it) },
) {
    init {
        val uri = try {
            URI(config.url)
        } catch (_: URISyntaxException) {
            throw IllegalArgumentException("Invalid gateway control URL")
        }
        require(
            (uri.scheme.equals("wss", ignoreCase = true) || uri.scheme.equals("ws", ignoreCase = true)) &&
                !uri.host.isNullOrEmpty(),
        ) { "Gateway control URL must be ws:// or wss:// with a host" }
    }

    @Volatile var state = GatewayConnectionState.DISCONNECTED
        private set

    @Volatile private var socket: WebSocket? = null
    private val startRequested = AtomicBoolean(false)
    private val stopRequested = AtomicBoolean(false)

    // Scheduler thread only.
    private var generation = 0
    private var stopped = false
    private var reconnectTask: GatewayCancelable? = null
    private var tickTask: GatewayCancelable? = null
    private var watchdogTask: GatewayCancelable? = null
    private var attempt = 0 // reconnect attempts since the last welcome
    private var lastError = ""

    fun start() {
        if (!startRequested.compareAndSet(false, true)) return
        scheduler.post(guarded { if (!stopped) connect() })
    }

    fun stop() {
        if (!stopRequested.compareAndSet(false, true)) return
        scheduler.post(guarded { terminal("stopped") })
    }

    /**
     * The device network came back: drop the current socket (it may be half-open) and connect
     * at once with a fresh backoff.  No-op before [start], after a terminal state, or while a
     * connection attempt is already in progress.
     */
    fun reconnectNow() {
        if (!startRequested.get() || stopRequested.get()) return
        scheduler.post(guarded {
            if (stopped || state == GatewayConnectionState.CONNECTING) return@guarded
            generation++ // callbacks from the old socket become stale
            reconnectTask?.cancel()
            tickTask?.cancel()
            watchdogTask?.cancel()
            try {
                socket?.cancel()
            } catch (_: Exception) {
            }
            socket = null
            backoff.reset()
            connect()
        })
    }

    /** Thread-safe.  False unless READY (after welcome) and the socket accepted the frame. */
    fun send(message: ClientMessage): Boolean {
        if (state != GatewayConnectionState.READY) return false
        return sendRaw(message)
    }

    private fun sendRaw(message: ClientMessage): Boolean =
        socket?.send(GatewayProtocol.encode(message)) ?: false

    // ---- connection lifecycle (scheduler thread) --------------------------

    private fun connect() {
        val gen = ++generation
        setState(GatewayConnectionState.CONNECTING, if (attempt > 0) retryInfo() else null)
        val request = Request.Builder()
            .url(config.url)
            .header(TOKEN_HEADER, config.token)
            .build()
        try {
            socket = socketFactory(request, SocketListener(gen))
        } catch (e: Exception) {
            log("control: connect error ${e.javaClass.simpleName}")
            handleDisconnect(gen, -1, "network")
            return
        }
        watchdogTask = scheduler.schedule(HANDSHAKE_TIMEOUT_MS, guarded {
            if (gen == generation && state == GatewayConnectionState.CONNECTING) {
                log("control: handshake timed out")
                socket?.cancel()
                handleDisconnect(gen, -1, "timeout")
            }
        })
    }

    private fun handleOpen(gen: Int) {
        if (gen != generation) return
        watchdogTask?.cancel()
        heartbeat.reset(clock())
        setState(GatewayConnectionState.CONNECTED, null)
        try {
            // config callbacks are app code and may throw
            sendRaw(Hello(client = config.client, lines = config.lines(), activeCalls = config.activeCalls()))
        } catch (e: Exception) {
            log("control: hello error ${e.javaClass.simpleName}")
            socket?.cancel()
            handleDisconnect(gen, -1, "hello error")
            return
        }
        // Pings and pongs must not keep a welcome-less connection alive.
        watchdogTask = scheduler.schedule(WELCOME_TIMEOUT_MS, guarded {
            if (gen == generation && state == GatewayConnectionState.CONNECTED) {
                log("control: no welcome in time")
                socket?.cancel()
                handleDisconnect(gen, -1, "no welcome")
            }
        })
        tickTask?.cancel()
        tickTask = scheduler.scheduleRepeating(TICK_MS, Runnable { tick(gen) })
    }

    private fun tick(gen: Int) {
        try {
            if (gen != generation) return
            when (heartbeat.poll(clock())) {
                GatewayHeartbeat.Action.NONE -> Unit
                GatewayHeartbeat.Action.SEND_PING -> sendRaw(Ping)
                GatewayHeartbeat.Action.DEAD -> {
                    log("control: no data for 45 s, treating connection as dead")
                    socket?.cancel()
                    handleDisconnect(gen, -1, "no data")
                }
            }
        } catch (e: Exception) {
            log("control: tick error ${e.javaClass.simpleName}")
        }
    }

    private fun handleText(gen: Int, text: String) {
        if (gen != generation) return
        heartbeat.onReceived(clock())
        when (val parsed = GatewayProtocol.decodeServer(text)) {
            is ParseResult.UnknownType -> log("control: ignoring unknown message type '${parsed.type.take(32)}'")
            is ParseResult.Malformed -> log("control: malformed message")
            is ParseResult.Ok -> dispatch(parsed.message)
        }
    }

    private fun dispatch(m: ServerMessage) {
        when (m) {
            is Ping -> sendRaw(Pong)
            is Pong -> Unit
            is Welcome -> {
                if (m.protocol != GatewayProtocol.VERSION) {
                    protocolError(ServerError(GatewayProtocol.ERROR_PROTOCOL_UNSUPPORTED, "server protocol ${m.protocol}"))
                    return
                }
                backoff.reset()
                attempt = 0
                watchdogTask?.cancel()
                setState(GatewayConnectionState.READY, null)
                safe { listener.onWelcome(m) }
            }
            is Dial -> safe { listener.onDial(m) }
            is MediaUrl -> safe { listener.onMediaUrl(m) }
            is RejectIncoming -> safe { listener.onRejectIncoming(m) }
            is Hangup -> safe { listener.onHangup(m) }
            is ServerError -> {
                log("control: server error code=${m.code.take(32)}")
                if (m.code == GatewayProtocol.ERROR_PROTOCOL_UNSUPPORTED) protocolError(m) else safe { listener.onError(m, false) }
            }
        }
    }

    /** Surface the error and retry with backoff (the server may be mid-deploy). */
    private fun protocolError(error: ServerError) {
        safe { listener.onError(error, false) }
        try {
            socket?.cancel()
        } catch (_: Exception) {
        }
        handleDisconnect(generation, -1, GatewayProtocol.ERROR_PROTOCOL_UNSUPPORTED)
    }

    /**
     * Only close code 4401 means a bad or revoked token, and 4409 means another connection took
     * over.  Everything else (any HTTP status, DNS/TLS/timeouts, other close codes) is retried
     * forever.  [label] is a short, safe description of the failure (never a URL or token).
     */
    private fun handleDisconnect(gen: Int, code: Int, label: String) {
        if (gen != generation || stopped) return
        when (code) {
            CLOSE_REPLACED -> {
                log("control: replaced by a newer connection (4409); not reconnecting")
                terminal("replaced")
            }
            CLOSE_AUTH -> {
                log("control: token rejected (4401); not reconnecting")
                terminal("auth_failed")
            }
            else -> reconnectLater(if (code >= 0) "close $code" else label)
        }
    }

    private fun retryInfo() = "Connecting… (attempt $attempt, last error: $lastError)"

    private fun reconnectLater(label: String) {
        generation++
        tickTask?.cancel()
        watchdogTask?.cancel()
        socket = null
        attempt++
        lastError = label
        setState(GatewayConnectionState.DISCONNECTED, retryInfo())
        val delay = backoff.nextDelayMs()
        log("control: reconnecting in ${delay / 1000} s (attempt $attempt, last error: $label)")
        reconnectTask = scheduler.schedule(delay, guarded { if (!stopped) connect() })
    }

    private fun terminal(detail: String) {
        if (stopped) return
        stopped = true
        generation++
        reconnectTask?.cancel()
        tickTask?.cancel()
        watchdogTask?.cancel()
        try {
            socket?.close(1000, "client stop")
        } catch (_: Exception) {
        }
        socket = null
        setState(GatewayConnectionState.STOPPED, detail)
        scheduler.shutdown()
    }

    private fun setState(s: GatewayConnectionState, detail: String?) {
        state = s
        safe { listener.onConnectionState(s, detail) }
    }

    /** Runnable that logs (class name only) instead of letting an exception kill the scheduler thread. */
    private fun guarded(block: () -> Unit) = Runnable {
        try {
            block()
        } catch (e: Exception) {
            log("control: task error ${e.javaClass.simpleName}")
        }
    }

    private inline fun safe(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            log("control: listener error ${e.javaClass.simpleName}")
        }
    }

    private inner class SocketListener(private val gen: Int) : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            post { handleOpen(gen) }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            post { handleText(gen, text) }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            post { handleDisconnect(gen, code, "close $code") }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            post { handleDisconnect(gen, code, "close $code") }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            // A short label only: exception messages can embed the URL.
            val label = errorLabel(t, response?.code ?: 0)
            post { handleDisconnect(gen, -1, label) }
        }

        private fun post(block: () -> Unit) {
            scheduler.post(guarded(block))
        }
    }

    companion object {
        private const val TAG = "GatewayControl"
        const val TOKEN_HEADER = "X-Gateway-Token"
        const val CLOSE_REPLACED = 4409
        const val CLOSE_AUTH = 4401


        internal fun errorLabel(t: Throwable, httpStatus: Int): String = when {
            httpStatus != 0 -> "HTTP $httpStatus"
            t is UnknownHostException -> "DNS"
            t is SSLException -> "TLS"
            t is InterruptedIOException -> "timeout" // includes SocketTimeoutException
            else -> "network"
        }

        const val HANDSHAKE_TIMEOUT_MS = 15_000L
        const val WELCOME_TIMEOUT_MS = 15_000L
        private const val TICK_MS = 1_000L
    }
}
