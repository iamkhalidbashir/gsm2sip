package com.callagent.gateway.service

/**
 * Pure bookkeeping for GatewayService start / reconnect / stop races (no Android).
 *
 * One init (STUN plus backend creation, tens of seconds) runs at a time.  Every [beginStart] /
 * [beginReconnect] returns a fresh generation; [publish] succeeds only for the current,
 * non-stopped generation, so a superseded init can never install its client.  All state changes
 * are atomic under one lock.
 */
internal class GatewayInitCoordinator {
    private val lock = Any()
    private var generation = 0
    private var initializing = false
    private var stopped = false
    private var published = false

    val isStopped: Boolean get() = synchronized(lock) { stopped }
    val initInFlight: Boolean get() = synchronized(lock) { initializing }
    val hasClient: Boolean get() = synchronized(lock) { published }

    /**
     * A start intent.  Null (skip) while running or while an init is in flight, unless stopped.
     * Otherwise clears the stopped state and returns the new init's generation.
     */
    fun beginStart(): Int? = synchronized(lock) {
        if (GatewayStartGuard.shouldSkip(stopped, published, initializing)) return null
        stopped = false
        published = false
        initializing = true
        ++generation
    }

    /** Rebuild after a network change.  Null if stopped or an init is already in flight. */
    fun beginReconnect(): Int? = synchronized(lock) {
        if (stopped || initializing) return null
        published = false
        initializing = true
        ++generation
    }

    fun isStale(gen: Int): Boolean = synchronized(lock) { GatewayStartGuard.isStale(gen, generation, stopped) }

    /**
     * Run [install] (which assigns the client fields) under the lock, only if [gen] is still the
     * current init and the service is not stopped.  False: nothing was installed.
     */
    fun publish(gen: Int, install: () -> Unit): Boolean = synchronized(lock) {
        if (GatewayStartGuard.isStale(gen, generation, stopped)) return false
        install()
        published = true
        true
    }

    /** The init thread is done; clears the in-flight flag only if no newer init took over. */
    fun finish(gen: Int) = synchronized(lock) {
        if (gen == generation) initializing = false
    }

    /** Stop requested.  False if already stopped.  Invalidates any init still running. */
    fun stop(): Boolean = synchronized(lock) {
        if (stopped) return false
        stopped = true
        published = false
        initializing = false
        generation++
        true
    }
}
