package com.callagent.gateway.rtp

import org.junit.Assert.assertEquals
import org.junit.Test

class RtpFramePacerTest {
    @Test
    fun spacesReadyFramesByTwentyMilliseconds() {
        var now = 0L
        val sleeps = mutableListOf<Long>()
        val pacer = RtpFramePacer(
            nowNanos = { now },
            sleepNanos = { duration -> sleeps += duration; now += duration },
        )

        pacer.awaitNextFrame()
        pacer.awaitNextFrame()

        assertEquals(listOf(20_000_000L), sleeps)
    }

    @Test
    fun resetsDeadlineAfterReaderStallInsteadOfBursting() {
        var now = 0L
        val sleeps = mutableListOf<Long>()
        val pacer = RtpFramePacer(
            nowNanos = { now },
            sleepNanos = { duration -> sleeps += duration; now += duration },
        )

        pacer.awaitNextFrame()
        now += 100_000_000L
        pacer.awaitNextFrame()
        pacer.awaitNextFrame()

        assertEquals(listOf(20_000_000L), sleeps)
    }
}
