package com.callagent.gateway.rtp

internal object Pcm16Gain {
    fun apply(pcm: ByteArray, gain: Int) {
        if (gain <= 1) return
        for (index in 0 until pcm.size / 2) {
            val low = pcm[index * 2].toInt() and 0xFF
            val high = pcm[index * 2 + 1].toInt()
            val sample = ((high shl 8) or low) * gain
            val saturated = sample.coerceIn(-32768, 32767)
            pcm[index * 2] = (saturated and 0xFF).toByte()
            pcm[index * 2 + 1] = ((saturated shr 8) and 0xFF).toByte()
        }
    }
}
