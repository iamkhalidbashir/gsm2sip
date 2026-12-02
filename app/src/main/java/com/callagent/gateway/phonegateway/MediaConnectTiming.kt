package com.callagent.gateway.phonegateway

import okhttp3.Dns
import okhttp3.Interceptor
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Phase timing for one media WebSocket connect, in ms since construction (the newWebSocket call).
 *
 * OkHttp 4.12 forces `EventListener.NONE` on WebSocket calls (RealWebSocket.connect) and skips
 * network interceptors for them (RealCall, `forWebSocket`), so a client EventListener never
 * fires.  Instead the per-call client gets: an application interceptor (dispatch = end of the
 * dispatcher queue, return = response headers), a [Dns] wrapper, and an [SSLSocketFactory]
 * wrapper (TLS start = TCP connected; handshake-completed listener = TLS end).
 * TCP connect is therefore measured as dnsEnd..tlsStart.
 *
 * Written on the OkHttp dispatcher thread, read by the thread waiting in beginMedia.
 */
class MediaConnectTiming(private val clock: () -> Long) {
    private val start = clock()

    @Volatile private var dispatched = UNSET
    @Volatile private var dnsStart = UNSET
    @Volatile private var dnsEnd = UNSET
    @Volatile private var addrs = 0
    @Volatile private var tlsStart = UNSET
    @Volatile private var tlsEnd = UNSET
    @Volatile private var response = UNSET
    @Volatile private var code = 0
    @Volatile private var failed = UNSET
    @Volatile private var error = ""

    private fun now() = clock() - start

    internal fun onDispatched() { if (dispatched == UNSET) dispatched = now() }
    internal fun onDnsStart() { if (dnsStart == UNSET) dnsStart = now() }
    internal fun onDnsEnd(count: Int) { dnsEnd = now(); addrs = count }
    internal fun onTlsStart() { if (tlsStart == UNSET) tlsStart = now() }
    internal fun onTlsEnd() { tlsEnd = now() }
    internal fun onResponseHeaders(httpCode: Int) { response = now(); code = httpCode }
    internal fun onFailed(t: Throwable) { failed = now(); error = t.javaClass.simpleName }

    /** One line; durations per phase, "-" = not reached, "pending" = started, not finished. */
    fun summary(host: String): String {
        val total = now()
        val queued = if (dispatched == UNSET) "pending" else "${dispatched}ms"
        val dns = dur(dnsStart, dnsEnd) + if (dnsEnd != UNSET) "(addrs=$addrs)" else ""
        val connect = dur(dnsEnd, tlsStart)
        // Some TLS stacks may not report handshake completion: then resp101 includes the TLS time.
        val tlsUnknown = tlsEnd == UNSET && response != UNSET && tlsStart != UNSET
        val tls = if (tlsUnknown) "?" else dur(tlsStart, tlsEnd)
        val resp = if (tlsUnknown) "${response - tlsStart}ms(incl tls)" else dur(tlsEnd, response)
        val respCode = if (response != UNSET) "(HTTP $code)" else ""
        val stage = when {
            failed != UNSET -> "failed"
            response != UNSET -> "done"
            tlsEnd != UNSET -> "awaiting101"
            tlsStart != UNSET -> "tls"
            dnsEnd != UNSET -> "connect"
            dnsStart != UNSET -> "dns"
            dispatched != UNSET -> "dispatched"
            else -> "queued"
        }
        val err = if (failed != UNSET) " error=$error@${failed}ms" else ""
        return "media timing: host=$host queued=$queued dns=$dns connect=$connect tls=$tls " +
            "resp101=$resp$respCode total=${total}ms stage=$stage$err"
    }

    /** Application interceptor: runs once the dispatcher has started the call. */
    val interceptor = Interceptor { chain ->
        onDispatched()
        try {
            chain.proceed(chain.request()).also { onResponseHeaders(it.code) }
        } catch (e: IOException) {
            onFailed(e)
            throw e
        }
    }

    fun dns(base: Dns): Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            onDnsStart()
            return base.lookup(hostname).also { onDnsEnd(it.size) }
        }
    }

    /** Delegates everything; only timestamps the TLS layering and the handshake completion. */
    fun sslSocketFactory(base: SSLSocketFactory): SSLSocketFactory = object : SSLSocketFactory() {
        override fun getDefaultCipherSuites(): Array<String> = base.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = base.supportedCipherSuites

        override fun createSocket(s: Socket?, host: String?, port: Int, autoClose: Boolean): Socket {
            onTlsStart()
            return base.createSocket(s, host, port, autoClose).also { tlsListen(it) }
        }

        override fun createSocket(host: String?, port: Int): Socket = base.createSocket(host, port)
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
            base.createSocket(host, port, localHost, localPort)
        override fun createSocket(host: InetAddress?, port: Int): Socket = base.createSocket(host, port)
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
            base.createSocket(address, port, localAddress, localPort)
    }

    private fun tlsListen(s: Socket) {
        (s as? SSLSocket)?.addHandshakeCompletedListener { onTlsEnd() }
    }

    private companion object {
        const val UNSET = -1L

        fun dur(from: Long, to: Long): String = when {
            from == UNSET -> "-"
            to == UNSET -> "pending"
            else -> "${to - from}ms"
        }
    }
}
