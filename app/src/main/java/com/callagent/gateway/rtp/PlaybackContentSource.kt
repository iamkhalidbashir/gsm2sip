package com.callagent.gateway.rtp

import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

sealed interface PlaybackContentSource {
    object RtpDecoded : PlaybackContentSource
    object Wave1LocalTone : PlaybackContentSource

    companion object {
        fun select(isDebug: Boolean, wave1Enabled: Boolean): PlaybackContentSource =
            if (isDebug && wave1Enabled) Wave1LocalTone else RtpDecoded
    }
}

internal class Wave1LocalToneSource {
    private var emittedFrames = 0
    private var emittedSamples = 0L

    fun nextFrame(): ByteArray? {
        if (emittedFrames == TOTAL_FRAMES) return null
        val pcm = ByteArray(SAMPLES_PER_FRAME * 2)
        for (index in 0 until SAMPLES_PER_FRAME) {
            val phase = 2.0 * PI * FREQUENCY_HZ * emittedSamples / SAMPLE_RATE
            val sample = (sin(phase) * AMPLITUDE).roundToInt().toShort()
            pcm[index * 2] = (sample.toInt() and 0xFF).toByte()
            pcm[index * 2 + 1] = ((sample.toInt() shr 8) and 0xFF).toByte()
            emittedSamples++
        }
        emittedFrames++
        return pcm
    }

    companion object {
        const val FREQUENCY_HZ = 1000
        const val SAMPLE_RATE = 8000
        const val AMPLITUDE = 7000
        const val SAMPLES_PER_FRAME = SAMPLE_RATE / 50
        const val TOTAL_FRAMES = 20 * 50
    }
}
