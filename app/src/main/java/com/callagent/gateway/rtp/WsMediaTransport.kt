package com.callagent.gateway.rtp

import android.util.Log
import com.callagent.gateway.phonegateway.UlawCodec
import com.callagent.gateway.phonegateway.GatewayHttp
import com.callagent.gateway.phonegateway.MediaConnectTiming
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Wire audio format negotiated in `media_url.audio.format`. */
enum class WsAudioFormat(val wire: String, val frameBytes: Int) {
    /** PCM16 little-endian, 8 kHz mono: 320 bytes per 20 ms. */
    PCM16("pcm16", 320),

    /** G.711 mu-law, 8 kHz mono: 160 bytes per 20 ms. */
    ULAW("ulaw", 160);

    companion object {
        fun fromWire(wire: String): WsAudioFormat? = values().firstOrNull { it.wire == wire }
    }
}

/**
 * [MediaTransport] over a Phone Gateway media WebSocket (one per call); see
 * docs/phone-gateway/plan-v4.2.md, "Media socket".
 *
 * Lifecycle choice: [start] only validates and prepares (no network), so a call whose local
 * audio fails to initialise never opens the media socket.  The socket connects in [beginMedia],
 * which [RtpSession] calls (see [connectAfterPlaybackReady]) once the playback / injection path
 * is up, so the agent's greeting is not clipped.  Capture frames before then are dropped.  [beginMedia] blocks the caller up to [openTimeoutMs]
 * waiting for the open; if the socket cannot open, the call is failed: [onClosed] is invoked
 * (asynchronously, via the callback executor) and all send/poll paths become no-ops.
 *
 * [onClosed] fires at most once, with a short reason, when the server sends
 * `{"event":"hangup"}`, the socket closes or fails (no resume), or the open fails.  It does
 * not fire for a local [stop].  The call layer uses it to hang up the GSM call.
 *
 * The [mediaUrl] is opaque (it carries a token) and is never logged.
 *
 * Playback buffer: at most [MAX_QUEUE_FRAMES] (5 = 100 ms) 20 ms frames; overflow drops the
 * oldest.  A new talk spurt (start, after `clear`, after >200 ms of silence) waits until
 * [PREBUFFER_FRAMES] (3 = 60 ms) are queued, or 60 ms passed since the first, before release.
 */
class WsMediaTransport(
    private val mediaUrl: String,
    private val format: WsAudioFormat,
    private val onClosed: (reason: String) -> Unit,
    private val openTimeoutMs: Long = OPEN_TIMEOUT_MS,
    /** Null: the real media client, with connect-phase timing (see [MediaConnectTiming]). */
    private val socketFactory: ((url: String, listener: WebSocketListener) -> WebSocket)? = null,
    /** Monotonic ms clock for buffering and pacing. */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    /** Wall clock: [lastReceivedTimeMs] is compared with System.currentTimeMillis() by RtpSession. */
    private val wallClock: () -> Long = System::currentTimeMillis,
    /** [onClosed] never runs on the OkHttp reader thread or inline in [beginMedia]. */
    private val callbackExecutor: Executor = CALLBACKS,
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
    private val log: (String) -> Unit = { Log.i(TAG, it) },
    /** Runs a task after a delay (ms); used to cancel a socket whose close is not acknowledged. */
    private val schedule: (Long, () -> Unit) -> Unit = { ms, task ->
        try {
            SCHEDULER.schedule(task, ms, TimeUnit.MILLISECONDS)
        } catch (_: RejectedExecutionException) {
        }
    },
    private val dispatcherStats: () -> String = GatewayHttp::dispatcherStats,
) : MediaTransport {

    override val captureSampleRate: Int = SAMPLE_RATE
    override val playbackSampleRate: Int = SAMPLE_RATE

    @Volatile private var tx = 0L
    @Volatile private var rx = 0L
    override val txFrameCount: Long get() = tx
    override val rxFrameCount: Long get() = rx

    @Volatile private var firstRx = ""
    @Volatile private var firstTx = ""
    override val firstRxInfo: String get() = firstRx
    override val firstTxInfo: String get() = firstTx

    @Volatile private var lastReceived = 0L
    // While the socket is open, text frames and WS pings keep it alive and agent silence is
    // normal, so report "now"; a dead socket is detected by OkHttp pings and closes the call.
    override val lastReceivedTimeMs: Long
        get() = if (opened && !closedFired.get() && !stopping) wallClock() else lastReceived

    override val playbackQueueSize: Int get() = synchronized(lock) { queue.size }

    @Volatile private var startErrorValue: String? = null
    override val startError: String? get() = startErrorValue

    @Volatile override var captureLevels: (() -> Pair<Int, Int>)? = null

    private val lock = Object()
    private val queue = ArrayDeque<ByteArray>()
    private var buffering = true
    private var bufferStartMs = 0L
    private var lastDequeueMs = 0L

    // Reader-thread only: bytes of a partial frame.
    private var remainder = ByteArray(0)

    @Volatile private var connectStartMs = 0L
    private val levels = MediaLevels()
    private var lastLevelsLogMs = 0L
    @Volatile private var socket: WebSocket? = null
    @Volatile private var opened = false
    private val openLatch = CountDownLatch(1)
    private val closedFired = AtomicBoolean(false)
    @Volatile private var stopping = false
    /** The socket reported closed or failed (OkHttp released it). */
    @Volatile private var socketDone = false

    override fun start(): Boolean {
        startErrorValue = null
        lastReceived = wallClock()
        if (mediaUrl.isBlank()) {
            startErrorValue = "Empty media URL"
            return false
        }
        return true
    }

    // Connect only once RtpSession has the playback path up (see MediaTransport).
    override val connectAfterPlaybackReady: Boolean get() = true

    /** Every [LEVELS_LOG_INTERVAL_MS]: one line of rx/tx audio level stats for the window, then reset. */
    private fun maybeLogLevels() {
        val now = clock()
        val line = synchronized(levels) {
            if (now - lastLevelsLogMs < LEVELS_LOG_INTERVAL_MS) return
            lastLevelsLogMs = now
            levels.drainLine()
        }
        log(line)
    }

    private fun sinceConnectMs() = clock() - connectStartMs

    // Host only: the path, query and run ids carry the media token.
    private fun hostForLog(): String = try {
        java.net.URI(mediaUrl).host ?: "unknown"
    } catch (_: Exception) {
        "unknown"
    }

    override fun beginMedia(isActive: () -> Boolean): Boolean {
        lastReceived = wallClock()
        connectStartMs = clock()
        lastLevelsLogMs = connectStartMs
        log("media: connecting to host ${hostForLog()} (format=${format.wire})")
        log("media: ${dispatcherStats()}")
        val timing = MediaConnectTiming(clock)
        try {
            socket = socketFactory?.invoke(mediaUrl, listener)
                ?: GatewayHttp.newMediaWebSocket(mediaUrl, listener, timing)
        } catch (e: Exception) {
            fail("media_open_failed")
            return false
        }
        if (stopping) { // stop() raced with the connect: close what we just opened
            socket?.cancel()
            return true
        }
        val ok = try {
            openLatch.await(openTimeoutMs, TimeUnit.MILLISECONDS) && opened
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (socketFactory == null) log(timing.summary(hostForLog()))
        if (!ok) {
            log("media: no handshake response after ${sinceConnectMs()} ms (timeout)")
            log("media: ${dispatcherStats()}")
            socket?.cancel()
            fail("media_open_failed")
            return false
        }
        lastReceived = wallClock()
        return true
    }

    override fun stop() {
        stopping = true
        openLatch.countDown()
        val ws = socket
        socket = null
        if (ws != null) {
            ws.close(1000, "call ended")
            // OkHttp waits up to 60 s for the peer's close, holding a dispatcher slot meanwhile.
            schedule(STOP_CANCEL_AFTER_MS) {
                if (!socketDone) {
                    log("media: close not acknowledged after $STOP_CANCEL_AFTER_MS ms, cancelling")
                    ws.cancel()
                }
            }
        }
        synchronized(lock) {
            queue.clear()
            lock.notifyAll()
        }
    }

    override fun sendPcmFrame(pcm: ByteArray, length: Int, sampleRate: Int) {
        val ws = socket ?: return
        if (!opened || closedFired.get()) return
        val src = if (length == pcm.size) pcm else pcm.copyOf(length)
        val pcm8k = when (sampleRate) {
            SAMPLE_RATE -> src
            16000 -> Pcm16Resample.downsample16kTo8k(src)
            else -> return
        }
        sendFrame(ws, toWire(pcm8k), pcmRms(pcm8k))
    }

    override fun sendSilence(durationMs: Long, isActive: () -> Boolean) {
        val silence = silenceFrame(format)
        val startMs = clock()
        var next = startMs
        while (clock() - startMs < durationMs && isActive() && !stopping) {
            val ws = socket
            val wait: Long
            if (ws != null && opened && !closedFired.get()) {
                sendFrame(ws, silence, 0)
                next += FRAME_MS
                wait = next - clock()
            } else {
                // Not (yet) open, or closed: keep the caller's pacing instead of returning at
                // once, otherwise the callers' `while (running) sendSilence(..)` loops spin.
                next = clock() + FRAME_MS
                wait = FRAME_MS
            }
            if (wait > 0) sleeper(wait)
        }
    }

    override fun pollPlaybackPcm(timeoutMs: Long): ByteArray? {
        var result: ByteArray? = null
        synchronized(lock) {
            val deadline = clock() + timeoutMs
            while (true) {
                val now = clock()
                if (queue.isNotEmpty()) {
                    val prebufferLeft = bufferStartMs + PREBUFFER_MAX_WAIT_MS - now
                    if (buffering && queue.size < PREBUFFER_FRAMES && prebufferLeft > 0) {
                        val wait = minOf(deadline - now, prebufferLeft)
                        if (wait <= 0) break
                        lock.wait(wait)
                        continue
                    }
                    buffering = false
                    lastDequeueMs = now
                    result = queue.pollFirst()
                    break
                }
                if (!buffering && now - lastDequeueMs > TALK_SPURT_GAP_MS) buffering = true
                val remaining = deadline - now
                if (remaining <= 0 || stopping) break
                lock.wait(remaining)
            }
        }
        return result
    }

    override fun trimPlaybackQueue(max: Int) {
        synchronized(lock) {
            while (queue.size > max) queue.pollFirst()
        }
    }

    // ---- socket events (OkHttp reader thread; internal for tests) ---------

    internal fun handleOpen(httpCode: Int? = null) {
        log("media: open after ${sinceConnectMs()} ms (HTTP ${httpCode ?: "none"})")
        opened = true
        openLatch.countDown()
    }

    internal fun handleBinary(bytes: ByteArray) {
        if (closedFired.get()) return
        lastReceived = wallClock()
        if (firstRx.isEmpty()) {
            firstRx = "format=${format.wire} chunk=${bytes.size}"
            log("media: first rx binary len=${bytes.size} hex=${hexHead(bytes)}")
            log("media: first rx frame after ${sinceConnectMs()} ms")
        }
        val data = if (remainder.isEmpty()) bytes else remainder + bytes
        val fb = format.frameBytes
        var offset = 0
        while (data.size - offset >= fb) {
            val pcm = toPcm(data.copyOfRange(offset, offset + fb))
            levels.recordRx(pcmRms(pcm))
            enqueueFrame(pcm)
            offset += fb
        }
        remainder = if (offset < data.size) data.copyOfRange(offset, data.size) else ByteArray(0)
        levels.recordRxMessage(bytes.size)
        maybeLogLevels()
    }

    internal fun handleText(text: String) {
        val event = try {
            JSONObject(text).optString("event", "")
        } catch (e: Exception) {
            ""
        }
        levels.recordText()
        // Event name only, and only known names: other values could echo server data.
        log("media: text event=${if (event == "clear" || event == "hangup") event else "other"}")
        when (event) {
            "clear" -> flushPlayback()
            "hangup" -> {
                fail("server_hangup")
                socket?.close(1000, "hangup")
            }
        }
    }

    internal fun handleClosed(code: Int) {
        socketDone = true
        if (!opened && !closedFired.get() && !stopping) {
            log("media: closed before open after ${sinceConnectMs()} ms, code $code")
        }
        openLatch.countDown()
        if (!stopping) fail("media_closed_$code")
    }

    internal fun handleFailure(t: Throwable, httpCode: Int? = null) {
        socketDone = true
        if (!closedFired.get() && !stopping) {
            log("media: failure after ${sinceConnectMs()} ms: ${t.javaClass.simpleName} (HTTP ${httpCode ?: "none"})")
        }
        openLatch.countDown()
        // Class name only: exception messages can embed the URL.
        if (!stopping) fail("media_failure_${t.javaClass.simpleName}")
    }

    // ---- internals --------------------------------------------------------

    private fun flushPlayback() {
        remainder = ByteArray(0)
        synchronized(lock) {
            queue.clear()
            buffering = true
        }
    }

    private fun enqueueFrame(pcm: ByteArray) {
        synchronized(lock) {
            if (queue.isEmpty()) bufferStartMs = clock()
            if (queue.size >= MAX_QUEUE_FRAMES) queue.pollFirst()
            queue.addLast(pcm)
            rx++
            lock.notifyAll()
        }
    }

    /** 20 ms PCM16 8 kHz to the wire format, padded/truncated to exactly one frame. */
    private fun toWire(pcm8k: ByteArray): ByteArray {
        val wire = if (format == WsAudioFormat.ULAW) UlawCodec.encode(pcm8k) else pcm8k
        return if (wire.size == format.frameBytes) wire else wire.copyOf(format.frameBytes)
    }

    private fun toPcm(frame: ByteArray): ByteArray =
        if (format == WsAudioFormat.ULAW) UlawCodec.decode(frame) else frame

    private fun sendFrame(ws: WebSocket, frame: ByteArray, rms: Int) {
        if (ws.queueSize() > MAX_SEND_QUEUE_FRAMES * format.frameBytes) return // consumer is stalled: drop, stay real-time
        if (ws.send(frame.toByteString())) {
            levels.recordTx(rms)
            maybeLogLevels()
            if (tx == 0L) {
                firstTx = "format=${format.wire} len=${frame.size}"
                log("media: first tx frame after ${sinceConnectMs()} ms")
            }
            tx++
        }
    }

    private fun fail(reason: String) {
        if (stopping) return // local stop: not a remote close
        if (closedFired.compareAndSet(false, true)) {
            log("media: closed ($reason)")
            openLatch.countDown()
            try {
                callbackExecutor.execute { onClosed(reason) }
            } catch (_: RejectedExecutionException) {
            }
        }
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) = handleOpen(response.code)
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = handleBinary(bytes.toByteArray())
        override fun onMessage(webSocket: WebSocket, text: String) = handleText(text)
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = handleClosed(code)
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = handleFailure(t, response?.code)
    }

    companion object {
        private const val TAG = "WsMediaTransport"
        /** Max wait for the media WebSocket upgrade; SayHi can be slow to accept (live: >5 s). */
        const val OPEN_TIMEOUT_MS = 15_000L
        const val LEVELS_LOG_INTERVAL_MS = 5_000L
        /** After a local close(1000), cancel the socket if the peer has not closed by then. */
        const val STOP_CANCEL_AFTER_MS = 2_000L

        /** RMS of PCM16 little-endian samples. */
        internal fun pcmRms(pcm: ByteArray): Int {
            val n = pcm.size / 2
            if (n == 0) return 0
            var sum = 0.0
            for (i in 0 until n) {
                val s = ((pcm[i * 2 + 1].toInt() shl 8) or (pcm[i * 2].toInt() and 0xFF)).toShort().toInt()
                sum += s.toDouble() * s
            }
            return Math.sqrt(sum / n).toInt()
        }

        /** First 16 bytes as hex (never more: frames are audio, but keep the log small). */
        internal fun hexHead(b: ByteArray): String =
            b.take(16).joinToString(" ") { "%02x".format(it.toInt() and 0xFF) }
        const val SAMPLE_RATE = 8000
        const val FRAME_MS = 20L
        const val MAX_QUEUE_FRAMES = 5
        const val PREBUFFER_FRAMES = 3
        private const val PREBUFFER_MAX_WAIT_MS = 60L
        private const val TALK_SPURT_GAP_MS = 200L
        private const val MAX_SEND_QUEUE_FRAMES = 32L

        private val CALLBACKS: Executor = Executors.newCachedThreadPool { r ->
            Thread(r, "ws-media-callback").apply { isDaemon = true }
        }

        private val SCHEDULER: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "ws-media-close").apply { isDaemon = true }
        }

        internal fun silenceFrame(format: WsAudioFormat): ByteArray = when (format) {
            WsAudioFormat.PCM16 -> ByteArray(format.frameBytes)
            WsAudioFormat.ULAW -> ByteArray(format.frameBytes) { 0xFF.toByte() }
        }
    }
}

/** Window counters for rx/tx frame RMS.  All access is synchronized on the instance. */
internal class MediaLevels {
    private var rxFrames = 0
    private var rxSum = 0L
    private var rxMax = 0
    private var rxNonzero = 0
    private var txFrames = 0
    private var txSum = 0L
    private var txMax = 0
    private var rxBytes = 0L
    private var lastFrameBytes = 0
    private var textMsgs = 0

    @Synchronized fun recordRx(rms: Int) {
        rxFrames++
        rxSum += rms
        if (rms > rxMax) rxMax = rms
        if (rms > 0) rxNonzero++
    }

    @Synchronized fun recordTx(rms: Int) {
        txFrames++
        txSum += rms
        if (rms > txMax) txMax = rms
    }

    @Synchronized fun recordRxMessage(bytes: Int) {
        rxBytes += bytes
        lastFrameBytes = bytes
    }

    @Synchronized fun recordText() {
        textMsgs++
    }

    /** The window's summary line; resets the window counters (lastFrameBytes persists). */
    @Synchronized fun drainLine(): String {
        val line = "media: rx frames=$rxFrames rms avg=${if (rxFrames > 0) rxSum / rxFrames else 0} " +
            "max=$rxMax nonzeroFrames=$rxNonzero | tx frames=$txFrames rms avg=" +
            "${if (txFrames > 0) txSum / txFrames else 0} max=$txMax | " +
            "rxBytes=$rxBytes lastFrameBytes=$lastFrameBytes textMsgs=$textMsgs"
        rxFrames = 0; rxSum = 0; rxMax = 0; rxNonzero = 0
        txFrames = 0; txSum = 0; txMax = 0
        rxBytes = 0; textMsgs = 0
        return line
    }
}
