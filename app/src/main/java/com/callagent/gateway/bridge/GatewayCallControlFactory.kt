package com.callagent.gateway.bridge

import android.content.Context
import android.util.Log

private const val TAG = "GatewayCallControl"

/**
 * Single hook where the SayHi Gateway call-control implementation is plugged in.
 * TODO(step3): replace the stub with the real WebSocket control client.
 */
fun createGatewayCallControl(context: Context, url: String, token: String): CallControlTransport {
    Log.e(TAG, "TODO(step3): gateway call control not implemented yet; using error stub")
    return UnimplementedGatewayCallControl()
}

/** Reports an error state on start and refuses every call.  Never ready. */
private class UnimplementedGatewayCallControl : CallControlTransport {
    override val name = "GATEWAY"
    override val readyInfo = "Gateway connected"
    override var listener: CallControlTransport.Listener? = null
    override val isReady = false
    override var logSink: ((String) -> Unit)? = null
    override var onConnectionLost: (() -> Unit)? = null

    override fun start() {
        val msg = "Gateway transport not implemented yet (TODO(step3))"
        Log.e(TAG, msg)
        logSink?.invoke(msg)
        listener?.onConnectionState(CallControlTransport.ConnectionState.FAILED, msg)
    }

    override fun stop() {}

    override fun offerIncomingCall(offer: CallControlTransport.IncomingOffer) {
        listener?.onOfferRejected(offer.callRef, "not_ready")
    }

    override fun acceptDial(callRef: String) {}
    override fun rejectDial(callRef: String, reason: String) {}
    override fun reportCallState(
        callRef: String,
        state: CallControlTransport.CallState,
        reason: String?,
    ) {}
    override fun endCall(
        callRef: String?,
        outcome: CallControlTransport.CallState,
        reason: String,
    ) {}
    override fun createMedia(callRef: String): CallControlTransport.CallMedia? = null
}
