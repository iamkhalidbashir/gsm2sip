package com.callagent.gateway.rtp

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class PcmPlaybackConverterTest {
    @Test
    fun convertsMono8kToStereo8k() {
        val mono = byteArrayOf(1, 0, 2, 0)

        assertArrayEquals(
            byteArrayOf(1, 0, 1, 0, 2, 0, 2, 0),
            PcmPlaybackConverter.convert(mono, inputRate = 8000, outputRate = 8000, outputChannels = 2),
        )
    }

    @Test
    fun downsamplesMono16kBeforeStereoExpansion() {
        val mono16k = byteArrayOf(10, 0, 20, 0, 30, 0, 40, 0)

        assertArrayEquals(
            byteArrayOf(15, 0, 15, 0, 35, 0, 35, 0),
            PcmPlaybackConverter.convert(mono16k, inputRate = 16000, outputRate = 8000, outputChannels = 2),
        )
    }
}
