package com.callagent.gateway.rtp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameworkCallUplinkPlaybackTest {
    @Test
    fun startsAndWritesWhenPstnAudioIsInterceptable() {
        val track = FakeCallUplinkTrack()
        val bridge = FakeCallUplinkBridge(interceptable = true, track = track)
        val playback = FrameworkCallUplinkPlayback(
            bridge = bridge,
            outputRate = 8000,
        )
        val pcm = byteArrayOf(0xE8.toByte(), 0x03, 0x18, 0xFC.toByte())

        assertTrue(playback.start())
        assertTrue(playback.write(pcm, inputRate = 8000))
        playback.close()
        assertFalse(playback.write(pcm, inputRate = 8000))
        assertTrue(playback.failureLog().contains("not active"))

        assertTrue(track.started)
        assertArrayEquals(pcm, track.written)
        assertTrue(track.released)
        assertTrue(bridge.modeActivated)
        assertFalse(bridge.modeRestored)
        assertEquals(5, bridge.requestedMode)
        assertEquals(
            "audioModeBefore=0 audioModeAfter=5 interceptable=true trackInitialized=true " +
                "trackState=1 playState=3 outputDevice=18 halHeadPosition=0 underruns=0 playRouted=true",
            playback.routeLog(),
        )
        assertEquals(
            "writes=1 requestedBytes=4 acceptedBytes=4 shortWrites=0 failedWrites=1 pcmRms=1000 pcmPeak=1000",
            playback.telemetryLog(),
        )
    }

    @Test
    fun recordsShortWritesAndAcceptedPcm() {
        val track = FakeCallUplinkTrack(writeResult = 2)
        val playback = FrameworkCallUplinkPlayback(
            bridge = FakeCallUplinkBridge(interceptable = true, track = track),
            outputRate = 8000,
        )
        val pcm = byteArrayOf(0xE8.toByte(), 0x03, 0x18, 0xFC.toByte())

        assertTrue(playback.start())
        assertFalse(playback.write(pcm, inputRate = 8000))

        assertTrue(playback.failureLog().contains("short write: 2/4"))
        assertEquals(
            "writes=1 requestedBytes=4 acceptedBytes=2 shortWrites=1 failedWrites=0 pcmRms=1000 pcmPeak=1000",
            playback.telemetryLog(),
        )
    }

    @Test
    fun refusesTrackCreationWhenPstnAudioIsNotInterceptable() {
        val bridge = FakeCallUplinkBridge(
            interceptable = false,
            track = FakeCallUplinkTrack(),
        )
        val playback = FrameworkCallUplinkPlayback(bridge = bridge, outputRate = 8000)

        assertFalse(playback.start())

        assertFalse(bridge.trackCreated)
        assertTrue(bridge.modeRestored)
        assertTrue(playback.failureLog().contains("not interceptable"))
    }
}

private class FakeCallUplinkBridge(
    private val interceptable: Boolean,
    private val track: FakeCallUplinkTrack,
) : CallUplinkBridge {
    var trackCreated = false
    var modeActivated = false
    var modeRestored = false
    var requestedMode = -1

    override fun activatePstnCallMode() {
        modeActivated = true
        requestedMode = 5
    }

    override fun audioMode(): Int = if (modeActivated && !modeRestored) 5 else 0

    override fun restoreAudioMode() {
        modeRestored = true
    }

    override fun isPstnCallAudioInterceptable(): Boolean = interceptable

    override fun createTrack(sampleRate: Int): CallUplinkTrack {
        trackCreated = true
        return track
    }
}

private class FakeCallUplinkTrack(
    private val writeResult: Int? = null,
) : CallUplinkTrack {
    override val initialized = true
    override val trackState = 1
    override val playState = 3
    override val outputDevice = 18
    override val halHeadPosition = 0L
    override val underrunCount = 0
    var started = false
    var released = false
    var written = byteArrayOf()

    override fun play() {
        started = true
    }

    override fun write(pcm: ByteArray): Int {
        val result = writeResult ?: pcm.size
        written = pcm.copyOf(result.coerceIn(0, pcm.size))
        return result
    }

    override fun stop() = Unit

    override fun release() {
        released = true
    }
}
