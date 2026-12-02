package com.callagent.gateway.phonegateway

import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Process-wide OkHttp clients (shared pool and dispatcher).  Never build a client per call. */
object GatewayHttp {
    /** Control socket client: liveness is the JSON heartbeat, so no read timeout or WS pings. */
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .connectTimeout(10, TimeUnit.SECONDS)
            .pingInterval(0, TimeUnit.MILLISECONDS)
            .build()
    }

    /** Media socket client: WebSocket pings every 10 s detect half-open sockets. */
    val mediaClient: OkHttpClient by lazy {
        client.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .pingInterval(10, TimeUnit.SECONDS)
            .build()
    }
}
