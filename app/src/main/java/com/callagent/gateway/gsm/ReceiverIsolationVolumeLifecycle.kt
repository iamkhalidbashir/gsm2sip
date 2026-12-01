package com.callagent.gateway.gsm

internal class ReceiverIsolationVolumeLifecycle(
    private val operations: Operations,
) {
    interface Operations {
        fun getVoiceVolume(): Int
        fun setVoiceVolume(volume: Int)
    }

    data class Result(
        val changed: Boolean = false,
        val restored: Boolean = false,
        val failure: Exception? = null,
    )

    private var enableAttempted = false
    private var previousVoiceVolume: Int? = null

    @Synchronized
    fun enable(enabled: Boolean): Result {
        if (!enabled || enableAttempted) return Result()
        enableAttempted = true
        val previous = try {
            operations.getVoiceVolume()
        } catch (exception: Exception) {
            return Result(failure = exception)
        }
        return try {
            operations.setVoiceVolume(RECEIVER_ISOLATION_VOLUME)
            previousVoiceVolume = previous
            Result(changed = true)
        } catch (exception: Exception) {
            Result(failure = exception)
        }
    }

    @Synchronized
    fun restore(): Result {
        val previous = previousVoiceVolume ?: return Result()
        previousVoiceVolume = null
        return try {
            operations.setVoiceVolume(previous)
            enableAttempted = false
            Result(restored = true)
        } catch (exception: Exception) {
            enableAttempted = false
            Result(failure = exception)
        }
    }

    private companion object {
        const val RECEIVER_ISOLATION_VOLUME = 1
    }
}
