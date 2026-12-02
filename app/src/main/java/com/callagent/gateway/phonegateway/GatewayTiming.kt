package com.callagent.gateway.phonegateway

/**
 * Reconnect delays: 1, 2, 5, 10, 30, 60 s, then 60 s forever, each with +-20 % jitter
 * (`random` returns [0, 1); inject a fixed value in tests, 0.5 means no jitter).
 */
class GatewayBackoff(
    private val stepsMs: LongArray = DEFAULT_STEPS_MS,
    private val random: () -> Double = { Math.random() },
) {
    private var index = 0

    /** Delay before the next attempt; advances the sequence. */
    fun nextDelayMs(): Long {
        val d = stepsMs[minOf(index, stepsMs.size - 1)]
        if (index < stepsMs.size) index++
        return Math.round(d * (1.0 - JITTER + 2 * JITTER * random()))
    }

    /** Call after a session was established (welcome received). */
    fun reset() {
        index = 0
    }

    companion object {
        val DEFAULT_STEPS_MS = longArrayOf(1_000, 2_000, 5_000, 10_000, 30_000, 60_000)
        const val JITTER = 0.2
    }
}

/**
 * Pure heartbeat bookkeeping.  Client sends a JSON ping every [pingIntervalMs];
 * the connection is dead after [deadAfterMs] with nothing received.
 * Not thread-safe; use from a single thread.
 */
class GatewayHeartbeat(
    private val pingIntervalMs: Long = 15_000,
    private val deadAfterMs: Long = 45_000,
) {
    enum class Action { NONE, SEND_PING, DEAD }

    private var lastReceivedMs = 0L
    private var lastPingSentMs = 0L

    /** Start a fresh connection at [nowMs]. */
    fun reset(nowMs: Long) {
        lastReceivedMs = nowMs
        lastPingSentMs = nowMs
    }

    /** Any frame received from the server counts as liveness. */
    fun onReceived(nowMs: Long) {
        lastReceivedMs = nowMs
    }

    /** Decide what to do at [nowMs]; when SEND_PING is returned the ping is considered sent. */
    fun poll(nowMs: Long): Action {
        if (nowMs - lastReceivedMs >= deadAfterMs) return Action.DEAD
        if (nowMs - lastPingSentMs >= pingIntervalMs) {
            lastPingSentMs = nowMs
            return Action.SEND_PING
        }
        return Action.NONE
    }
}
