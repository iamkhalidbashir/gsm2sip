package com.callagent.gateway.phonegateway

import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.Dns
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/**
 * Process-wide OkHttp clients.  Never build a client from scratch per call; per-call variants
 * use newBuilder() and so keep the shared pool and dispatcher.
 *
 * Control and media each get their own [Dispatcher].  In OkHttp 4 a WebSocket's AsyncCall
 * keeps its running slot for the socket's whole life (the reader loop runs inside
 * onResponse), and a close(1000) socket can keep it up to 60 s waiting for the peer's close.
 * With the default limits (maxRequestsPerHost = 5) and control + media on one host, a new
 * media socket could sit silently in the ready queue.  The limits below keep WebSockets from
 * ever queueing.
 */
object GatewayHttp {
    const val MAX_REQUESTS = 64
    const val MAX_REQUESTS_PER_HOST = 16

    /** Disables Nagle: 20 ms media frames must leave immediately, not be coalesced into bursts. */
    internal object NoDelaySocketFactory : SocketFactory() {
        private val base = SocketFactory.getDefault()
        private fun Socket.noDelay(): Socket = apply { tcpNoDelay = true }
        override fun createSocket(): Socket = base.createSocket().noDelay()
        override fun createSocket(host: String?, port: Int): Socket = base.createSocket(host, port).noDelay()
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
            base.createSocket(host, port, localHost, localPort).noDelay()
        override fun createSocket(host: InetAddress?, port: Int): Socket = base.createSocket(host, port).noDelay()
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
            base.createSocket(address, port, localAddress, localPort).noDelay()
    }

    /** Last good lookup per host, reused for [DNS_CACHE_MS]: mobile DNS has taken 8.5 s at call start. */
    internal object CachingDns : Dns {
        const val DNS_CACHE_MS = 10 * 60_000L
        private val cache = ConcurrentHashMap<String, Pair<Long, List<InetAddress>>>()
        override fun lookup(hostname: String): List<InetAddress> {
            val now = System.currentTimeMillis()
            cache[hostname]?.let { (at, addrs) -> if (now - at < DNS_CACHE_MS) return addrs }
            return try {
                Dns.SYSTEM.lookup(hostname).also { cache[hostname] = now to it }
            } catch (e: java.net.UnknownHostException) {
                cache[hostname]?.second ?: throw e // stale beats failing the call
            }
        }
    }

    val controlDispatcher: Dispatcher = newDispatcher()
    val mediaDispatcher: Dispatcher = newDispatcher()

    private fun newDispatcher() = Dispatcher().apply {
        maxRequests = MAX_REQUESTS
        maxRequestsPerHost = MAX_REQUESTS_PER_HOST
    }

    /** Control socket client: liveness is the JSON heartbeat, so no read timeout or WS pings. */
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dispatcher(controlDispatcher)
            .socketFactory(NoDelaySocketFactory)
            .dns(CachingDns)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .connectTimeout(10, TimeUnit.SECONDS)
            .pingInterval(0, TimeUnit.MILLISECONDS)
            .build()
    }

    /** Media socket client: WebSocket pings every 10 s detect half-open sockets. */
    val mediaClient: OkHttpClient by lazy {
        client.newBuilder()
            .dispatcher(mediaDispatcher)
            .connectTimeout(10, TimeUnit.SECONDS)
            .pingInterval(10, TimeUnit.SECONDS)
            .build()
    }

    /** Opens a media WebSocket whose connect phases are recorded into [timing]. */
    fun newMediaWebSocket(url: String, listener: WebSocketListener, timing: MediaConnectTiming): WebSocket {
        val base = mediaClient
        val builder = base.newBuilder()
            .addInterceptor(timing.interceptor)
            .dns(timing.dns(base.dns))
        val trustManager = base.x509TrustManager
        if (trustManager != null) builder.sslSocketFactory(timing.sslSocketFactory(base.sslSocketFactory), trustManager)
        return builder.build().newWebSocket(Request.Builder().url(url).build(), listener)
    }

    fun dispatcherStats(): String =
        "dispatcher control running=${controlDispatcher.runningCallsCount()} " +
            "queued=${controlDispatcher.queuedCallsCount()} | " +
            "media running=${mediaDispatcher.runningCallsCount()} queued=${mediaDispatcher.queuedCallsCount()}"
}
