package com.callagent.gateway.rtp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

class Wave1LocalToneSourceTest {
    @Test
    fun generatesTwentyMillisecondMonoFrameAtOneKilohertz() {
        // Given: the bounded Wave 1 tone source.
        val source = Wave1LocalToneSource()

        // When: the first frame is generated.
        val frame = requireNotNull(source.nextFrame())
        val samples = decode(frame)

        // Then: it is 20 ms of continuous 8 kHz PCM with the expected cycle.
        assertEquals(320, frame.size)
        assertArrayEquals(
            shortArrayOf(0, 4950, 7000, 4950, 0, -4950, -7000, -4950),
            samples.copyOfRange(0, 8),
        )
        assertEquals(7000, samples.maxOf { kotlin.math.abs(it.toInt()) })
        val rms = sqrt(samples.sumOf { it.toDouble() * it } / samples.size)
        assertTrue("rms=$rms", rms in 4949.0..4950.0)
    }

    @Test
    fun preservesPhaseAcrossFrameBoundary() {
        // Given: one complete 20 ms frame has already been generated.
        val source = Wave1LocalToneSource()
        val first = decode(requireNotNull(source.nextFrame()))

        // When: the next frame is generated.
        val second = decode(requireNotNull(source.nextFrame()))

        // Then: the waveform continues at the next sample without a reset discontinuity.
        assertEquals(-4950, first.last().toInt())
        assertEquals(0, second[0].toInt())
        assertEquals(4950, second[1].toInt())
    }

    @Test
    fun completesAfterExactlyTwentySeconds() {
        // Given: the bounded Wave 1 tone source.
        val source = Wave1LocalToneSource()

        // When: all one thousand 20 ms frames are consumed.
        repeat(1000) { assertEquals(320, requireNotNull(source.nextFrame()).size) }

        // Then: no additional PCM is produced.
        assertNull(source.nextFrame())
    }

    @Test
    fun selectsToneOnlyForExplicitDebugBuild() {
        // Given: all build-mode and explicit-flag combinations.
        val releaseRequested = PlaybackContentSource.select(isDebug = false, wave1Enabled = true)
        val debugDefault = PlaybackContentSource.select(isDebug = true, wave1Enabled = false)
        val debugRequested = PlaybackContentSource.select(isDebug = true, wave1Enabled = true)

        // When: playback content is selected.
        // Then: only explicit debug activation can select the diagnostic tone.
        assertSame(PlaybackContentSource.RtpDecoded, releaseRequested)
        assertSame(PlaybackContentSource.RtpDecoded, debugDefault)
        assertSame(PlaybackContentSource.Wave1LocalTone, debugRequested)
    }

    private fun decode(pcm: ByteArray): ShortArray = ShortArray(pcm.size / 2) { index ->
        val low = pcm[index * 2].toInt() and 0xFF
        val high = pcm[index * 2 + 1].toInt()
        ((high shl 8) or low).toShort()
    }
}
