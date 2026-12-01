package com.callagent.gateway.rtp

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaBeginTimingTest {
    @Test
    fun rtpOpensMediaBeforeAudioThreadsAsBefore() {
        assertEquals(MediaBeginTiming.BEFORE_AUDIO_THREADS, MediaBeginTiming.select(false))
    }

    @Test
    fun gatewayOpensMediaAfterPlaybackIsReady() {
        assertEquals(MediaBeginTiming.AFTER_PLAYBACK_READY, MediaBeginTiming.select(true))
    }
}
