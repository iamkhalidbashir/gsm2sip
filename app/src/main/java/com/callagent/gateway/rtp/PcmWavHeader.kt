package com.callagent.gateway.rtp

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal object PcmWavHeader {
    fun streaming(channels: Int, rate: Int, bits: Int): ByteArray {
        val blockAlign = channels * bits / 8
        val byteRate = rate * blockAlign
        val dataSize = Int.MAX_VALUE - (Int.MAX_VALUE % blockAlign)
        return ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(dataSize + 36)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(channels.toShort())
            putInt(rate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bits.toShort())
            put("data".toByteArray())
            putInt(dataSize)
        }.array()
    }
}
