package com.callagent.gateway.rtp

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class Pcm16GainTest {
    @Test
    fun gainFiveMultipliesSpeechAndSaturatesPcm16Limits() {
        val pcm = pcm16(0, 1_000, -1_000, 4_096, -4_096, 32_767, -32_768)

        Pcm16Gain.apply(pcm, 5)

        assertArrayEquals(pcm16(0, 5_000, -5_000, 20_480, -20_480, 32_767, -32_768), pcm)
    }

    private fun pcm16(vararg samples: Int): ByteArray = ByteArray(samples.size * 2).also { pcm ->
        samples.forEachIndexed { index, sample ->
            pcm[index * 2] = (sample and 0xFF).toByte()
            pcm[index * 2 + 1] = ((sample shr 8) and 0xFF).toByte()
        }
    }
}
