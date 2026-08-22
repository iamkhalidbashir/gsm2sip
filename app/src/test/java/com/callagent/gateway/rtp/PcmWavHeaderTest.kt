package com.callagent.gateway.rtp

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PcmWavHeaderTest {
    @Test
    fun createsStreamingStereoPcmHeader() {
        val header = PcmWavHeader.streaming(channels = 2, rate = 8000, bits = 16)
        val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)

        assertEquals(44, header.size)
        assertEquals("RIFF", String(header, 0, 4))
        assertEquals("WAVE", String(header, 8, 4))
        assertEquals(2, buffer.getShort(22).toInt())
        assertEquals(8000, buffer.getInt(24))
        assertEquals(32000, buffer.getInt(28))
        assertEquals(4, buffer.getShort(32).toInt())
        assertEquals(16, buffer.getShort(34).toInt())
        assertEquals("data", String(header, 36, 4))
        assertEquals(2_147_483_644, buffer.getInt(40))
    }
}
