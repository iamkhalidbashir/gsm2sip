package com.callagent.gateway.phonegateway

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class UlawCodecTest {
    @Test
    fun matchesG711Anchors() {
        assertEquals(0xFF, UlawCodec.encodeSample(0).toInt() and 0xFF)
        assertEquals(0, UlawCodec.decodeSample(0xFF.toByte()))
        assertEquals(-32124, UlawCodec.decodeSample(0x00.toByte()))
        assertEquals(32124, UlawCodec.decodeSample(0x80.toByte()))
    }

    @Test
    fun roundTripStaysWithinQuantizationStep() {
        for (x in -32000..32000 step 7) {
            val y = UlawCodec.decodeSample(UlawCodec.encodeSample(x))
            assertTrue("x=$x y=$y", abs(x - y) <= (abs(x) + 132) / 32 + 1)
        }
    }

    @Test
    fun decodedValuesReencodeToSameByte() {
        for (b in 0..255) {
            if (b == 0x7F) continue // negative zero, canonicalised to 0xFF
            val s = UlawCodec.decodeSample(b.toByte())
            assertEquals(b, UlawCodec.encodeSample(s).toInt() and 0xFF)
        }
    }

    @Test
    fun bufferHelpersConvertWholeFrames() {
        val pcm = ByteArray(320) { (it * 7).toByte() }
        val enc = UlawCodec.encode(pcm)
        assertEquals(160, enc.size)
        val dec = UlawCodec.decode(enc)
        assertEquals(320, dec.size)
        assertArrayEquals(enc, UlawCodec.encode(dec))
    }
}
