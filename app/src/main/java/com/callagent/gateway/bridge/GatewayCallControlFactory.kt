package com.callagent.gateway.bridge

import android.content.Context
import com.callagent.gateway.BuildConfig
import com.callagent.gateway.phonegateway.ActiveCall
import com.callagent.gateway.phonegateway.ClientInfo
import com.callagent.gateway.phonegateway.ClientMessage
import com.callagent.gateway.phonegateway.GatewayConnectionState
import com.callagent.gateway.phonegateway.GatewayControlConfig
import com.callagent.gateway.phonegateway.GatewayControlConnection
import com.callagent.gateway.phonegateway.GatewayControlListener
import com.callagent.gateway.phonegateway.GatewayScheduler
import com.callagent.gateway.phonegateway.HelloLine

/**
 * The single hook GatewayService uses to get the SayHi Gateway backend.  [url] is the control
 * socket URL (wss://.../api/v1/telephony/ws/gateway/control); [token] is never logged.
 * An invalid URL surfaces as an exception from [CallControlTransport.start].
 */
@Suppress("UNUSED_PARAMETER")
fun createGatewayCallControl(
    context: Context,
    url: String,
    token: String,
    lineId: String = DEFAULT_LINE_ID,
    lineNumber: String? = null,
): CallControlTransport = GatewayCallControl(
    lineId = lineId,
    lineNumber = lineNumber,
    linkFactory = GatewayLinkFactory { lines, activeCalls, listener, scheduler ->
        RealGatewayLink(url, token, lines, activeCalls, listener, scheduler)
    },
)

const val DEFAULT_LINE_ID = "sim1"

/** [GatewayLink] backed by a real [GatewayControlConnection]. */
private class RealGatewayLink(
    url: String,
    token: String,
    lines: () -> List<HelloLine>,
    activeCalls: () -> List<ActiveCall>,
    listener: GatewayControlListener,
    scheduler: GatewayScheduler,
) : GatewayLink {
    private val connection = GatewayControlConnection(
        config = GatewayControlConfig(
            url = url,
            token = token,
            client = ClientInfo("callagent-gateway", BuildConfig.VERSION_NAME),
            lines = lines,
            activeCalls = activeCalls,
        ),
        listener = listener,
        scheduler = scheduler,
    )

    override val isReady: Boolean get() = connection.state == GatewayConnectionState.READY
    override fun start() = connection.start()
    override fun stop() = connection.stop()
    override fun reconnectNow() = connection.reconnectNow()
    override fun send(message: ClientMessage): Boolean = connection.send(message)
}
