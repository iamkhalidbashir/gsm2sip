package com.callagent.gateway.rtp

import org.junit.Assert.assertEquals
import org.junit.Test

class PcmaCodecTest {
    @Test
    fun encodesStandardALawVectors() {
        // Given: PCM samples spanning quiet speech and representative louder values.
        val vectors = mapOf(
            -100 to 0x53,
            -16 to 0x55,
            0 to 0xD5,
            16 to 0xD4,
            100 to 0xD3,
            -1000 to 0x7A,
            1000 to 0xFA,
            -10000 to 0x36,
            10000 to 0xB6,
        )

        // When: each PCM sample is encoded as one G.711 A-law sample.
        // Then: the encoded octet matches the standard G.711 A-law vector.
        vectors.forEach { (pcm, expected) ->
            assertEquals(expected, PcmaCodec.encodeSample(pcm.toShort()).toInt() and 0xFF)
        }
    }

    @Test
    fun lowAmplitudeSampleRoundTripsToStandardQuantizedValue() {
        // Given: a low-amplitude positive PCM sample.
        val pcm = 100.toShort()

        // When: the sample is encoded and decoded at the codec's low level.
        val encoded = PcmaCodec.encodeSample(pcm)
        val decoded = PcmaCodec.decodeSample(encoded)

        // Then: it is quantized near the standard decoded value, not grossly amplified.
        assertEquals(0xD3, encoded.toInt() and 0xFF)
        assertEquals(104, decoded.toInt())
    }
}
