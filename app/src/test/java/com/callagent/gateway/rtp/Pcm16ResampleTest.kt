package com.callagent.gateway.rtp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class Pcm16ResampleTest {
    private fun pcm16(samples: List<Int>): ByteArray {
        val out = ByteArray(samples.size * 2)
        samples.forEachIndexed { i, s ->
            out[i * 2] = (s and 0xFF).toByte()
            out[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
        }
        return out
    }

    @Test
    fun downsampleThenEncode8kMatchesPcmaEncodeOf16k() {
        // Given: a fixed 20 ms 16 kHz frame with positive and negative samples.
        val frame = pcm16(List(320) { ((it * 997) % 20000) - 10000 })

        // When: encoded via the shared downsampler vs the legacy PcmaCodec.encode.
        val viaResample = PcmaCodec.encode8k(Pcm16Resample.downsample16kTo8k(frame))
        val legacy = PcmaCodec.encode(frame)

        // Then: bytes are identical.
        assertArrayEquals(legacy, viaResample)
    }

    @Test
    fun upsampleKeepsOriginalSamplesAndInterpolatesMidpoints() {
        // Given: four 8 kHz samples.
        val out = Pcm16Resample.upsample8kTo16k(pcm16(listOf(0, 160, 320, 480)))

        // Then: output has twice the samples; evens are the originals.
        assertEquals(16, out.size)
        fun at(i: Int) = ((out[i * 2 + 1].toInt() shl 8) or (out[i * 2].toInt() and 0xFF)).toShort().toInt()
        assertEquals(0, at(0))
        assertEquals(160, at(2))
        assertEquals(320, at(4))
        assertEquals(480, at(6))
        // Catmull-Rom midpoint between 160 and 320 with neighbours 0 and 480: (-0+1440+2880-480+8)>>4 = 240
        assertEquals(240, at(3))
    }
}
