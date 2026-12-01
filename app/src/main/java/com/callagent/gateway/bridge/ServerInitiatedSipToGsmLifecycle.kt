package com.callagent.gateway.bridge

import com.callagent.gateway.gsm.CallAudioSetupPolicy

internal class ServerInitiatedSipToGsmLifecycle<T> {
    data class Pending<T>(
        val call: T,
        val audioSetupPolicy: CallAudioSetupPolicy,
        val generation: Long,
    )

    private var pending: Pending<T>? = null
    private var active: Pending<T>? = null
    private var generation = 0L

    @Synchronized
    fun begin(call: T, audioSetupPolicy: CallAudioSetupPolicy) {
        generation++
        active = null
        pending = Pending(call, audioSetupPolicy, generation)
    }

    @Synchronized
    fun takeForGsmActive(): Pending<T>? = pending.also {
        pending = null
        active = it
    }

    @Synchronized
    fun cancel(call: T): Boolean {
        if (pending?.call === call) {
            pending = null
        } else if (active?.call === call) {
            active = null
        } else {
            return false
        }
        generation++
        return true
    }

    @Synchronized
    fun clear() {
        pending = null
        active = null
        generation++
    }

    @Synchronized
    fun runIfCurrent(handoff: Pending<T>, action: () -> Unit): Boolean {
        if (active !== handoff || handoff.generation != generation) return false
        action()
        return true
    }

    @Synchronized
    fun isCurrent(handoff: Pending<T>): Boolean =
        active === handoff && handoff.generation == generation
}
