package com.callagent.gateway.service

/** Pure decisions for GatewayService start / init races. */
internal object GatewayStartGuard {
    /**
     * A start intent is redundant while the gateway is running (a client exists) or a client is
     * still being built (STUN and backend creation can take tens of seconds).
     */
    fun shouldSkip(stopped: Boolean, hasClient: Boolean, initInFlight: Boolean): Boolean =
        !stopped && (hasClient || initInFlight)

    /** An init thread must discard what it built if it was superseded or the service stopped. */
    fun isStale(capturedGeneration: Int, currentGeneration: Int, stopped: Boolean): Boolean =
        stopped || capturedGeneration != currentGeneration
}
