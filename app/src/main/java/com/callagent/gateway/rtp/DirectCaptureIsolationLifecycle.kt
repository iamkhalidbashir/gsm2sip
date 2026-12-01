package com.callagent.gateway.rtp

internal class DirectCaptureIsolationLifecycle(
    private val operations: Operations,
    private val isolatePhysicalMic: Boolean,
) {
    interface Operations {
        fun startDirectCapture(): Boolean
        fun closeDirectCapture()
        fun disableCaptureTap(): Boolean
        fun preflightVoiceTxDeviceMute(): Boolean
        fun muteVoiceTxDevice(): Boolean
        fun restoreVoiceTxDevice(): Boolean
    }

    data class Result(
        val started: Boolean = false,
        val clean: Boolean = true,
        val fatal: Boolean = false,
    )

    private var captureAttempted = false
    private var physicalMuteCleanupRequired = false
    private var cleanupComplete = false
    private var cleanupResult = Result()

    @Synchronized
    fun start(): Result {
        if (cleanupComplete) return cleanupResult.copy(started = false)
        captureAttempted = true
        val captureStarted = try {
            operations.startDirectCapture()
        } catch (_: Exception) {
            false
        }
        if (!captureStarted) return cleanup()
        if (!isolatePhysicalMic) return Result(started = true)

        val preflight = try {
            operations.preflightVoiceTxDeviceMute()
        } catch (_: Exception) {
            false
        }
        if (!preflight) return cleanup()
        physicalMuteCleanupRequired = true
        val muted = try {
            operations.muteVoiceTxDevice()
        } catch (_: Exception) {
            false
        }
        if (!muted || cleanupComplete) return cleanup()
        return Result(started = true)
    }

    @Synchronized
    fun cleanup(): Result {
        if (cleanupComplete) return cleanupResult
        cleanupComplete = true
        var clean = true
        if (captureAttempted) {
            try {
                operations.closeDirectCapture()
            } catch (_: Exception) {
                clean = false
            }
        }
        if (physicalMuteCleanupRequired) {
            try {
                if (!operations.restoreVoiceTxDevice()) clean = false
            } catch (_: Exception) {
                clean = false
            }
        }
        try {
            if (!operations.disableCaptureTap()) clean = false
        } catch (_: Exception) {
            clean = false
        }
        cleanupResult = Result(clean = clean, fatal = !clean)
        return cleanupResult
    }
}
