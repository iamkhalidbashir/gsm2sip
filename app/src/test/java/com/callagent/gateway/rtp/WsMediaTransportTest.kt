package com.callagent.gateway.rtp

import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WsMediaTransportTest {
    private class FakeSocket : WebSocket {
        val binary = mutableListOf<ByteArray>()
        var closedWith: Int? = null
        var queued = 0L
        override fun request(): Request = Request.Builder().url("http://example.invalid/").build()
        override fun queueSize(): Long = queued
        override fun send(text: String): Boolean = true
        override fun send(bytes: ByteString): Boolean {
            binary += bytes.toByteArray()
            return true
        }
        override fun close(code: Int, reason: String?): Boolean {
            closedWith = code
            return true
        }
        var cancelled = false
        override fun cancel() {
            cancelled = true
        }
    }

    private class Harness(format: WsAudioFormat) {
        val socket = FakeSocket()
        val closedReasons = mutableListOf<String>()
        var now = 1_000L
        var url: String? = null
        val logs = mutableListOf<String>()
        var onConnect: () -> Unit = {}
        val scheduled = mutableListOf<Pair<Long, () -> Unit>>()
        val transport = WsMediaTransport(
            mediaUrl = "wss://example.invalid/opaque/TOKEN",
            format = format,
            onClosed = { closedReasons += it },
            openTimeoutMs = 50,
            socketFactory = { u, _: WebSocketListener -> url = u; onConnect(); socket },
            clock = { now },
            wallClock = { now },
            callbackExecutor = java.util.concurrent.Executor { it.run() },
            sleeper = { now += it },
            log = { logs += it },
            schedule = { ms, task -> scheduled += ms to task },
            dispatcherStats = { "dispatcher control running=1 queued=0 | media running=0 queued=0" },
        )

        /** start + beginMedia with the socket opening immediately (open signalled before await). */
        fun open() {
            assertTrue(transport.start())
            transport.handleOpen()
            transport.beginMedia { true }
        }
    }

    private fun pcmFrame(seed: Int) = ByteArray(320) { (it + seed).toByte() }

    @Test
    fun socketConnectsToUrlExactlyAsGivenInBeginMedia() {
        val h = Harness(WsAudioFormat.PCM16)
        assertTrue(h.transport.start())
        assertNull(h.url) // start() does not touch the network
        h.transport.handleOpen()
        h.transport.beginMedia { true }
        assertEquals("wss://example.invalid/opaque/TOKEN", h.url)
        assertTrue(h.closedReasons.isEmpty())
    }

    @Test
    fun failsTheCallWhenSocketDoesNotOpenInTime() {
        val h = Harness(WsAudioFormat.PCM16)
        h.transport.start()
        h.transport.beginMedia { true } // never opened: latch times out
        assertEquals(listOf("media_open_failed"), h.closedReasons)
        h.transport.sendPcmFrame(pcmFrame(0), 320, 8000)
        assertEquals(0, h.socket.binary.size)
    }

    @Test
    fun splitsArbitraryChunksIntoExactTwentyMsFrames() {
        val h = Harness(WsAudioFormat.PCM16)
        h.open()
        val all = ByteArray(960) { it.toByte() } // 3 frames
        h.transport.handleBinary(all.copyOfRange(0, 100))
        assertEquals(0, h.transport.playbackQueueSize)
        h.transport.handleBinary(all.copyOfRange(100, 700))
        assertEquals(2, h.transport.playbackQueueSize)
        h.transport.handleBinary(all.copyOfRange(700, 960))
        assertEquals(3, h.transport.playbackQueueSize)
        assertEquals(3L, h.transport.rxFrameCount)

        val f0 = h.transport.pollPlaybackPcm(0)!!
        assertEquals(320, f0.size)
        assertArrayEquals(all.copyOfRange(0, 320), f0)
        assertArrayEquals(all.copyOfRange(320, 640), h.transport.pollPlaybackPcm(0))
        assertArrayEquals(all.copyOfRange(640, 960), h.transport.pollPlaybackPcm(0))
        assertNull(h.transport.pollPlaybackPcm(0))
    }

    @Test
    fun ulawFramesDecodeToPcm320() {
        val h = Harness(WsAudioFormat.ULAW)
        h.open()
        repeat(3) { h.transport.handleBinary(ByteArray(160) { 0xFF.toByte() }) }
        val f = h.transport.pollPlaybackPcm(0)!!
        assertEquals(320, f.size)
        assertTrue(f.all { it == 0.toByte() })
    }

    @Test
    fun playbackQueueIsBoundedToOneHundredMsAndDropsOldest() {
        val h = Harness(WsAudioFormat.PCM16)
        h.open()
        for (i in 0 until 8) h.transport.handleBinary(pcmFrame(i))
        assertEquals(5, h.transport.playbackQueueSize)
        assertArrayEquals(pcmFrame(3), h.transport.pollPlaybackPcm(0))
    }

    @Test
    fun trimPlaybackQueueDropsOldestUntilMax() {
        val h = Harness(WsAudioFormat.PCM16)
        h.open()
        for (i in 0 until 5) h.transport.handleBinary(pcmFrame(i))
        h.transport.trimPlaybackQueue(3)
        assertEquals(3, h.transport.playbackQueueSize)
        assertArrayEquals(pcmFrame(2), h.transport.pollPlaybackPcm(0))
    }

    @Test
    fun prebuffersSixtyMsBeforeReleasingFirstFrame() {
        val h = Harness(WsAudioFormat.PCM16)
        h.open()
        h.transport.handleBinary(pcmFrame(0)) // 1 frame < 3, not yet 60 ms
        assertNull(h.transport.pollPlaybackPcm(0))
        h.now += 60 // 60 ms since first frame queued
        assertArrayEquals(pcmFrame(0), h.transport.pollPlaybackPcm(0))
    }

    @Test
    fun releasesImmediatelyOnceThreeFramesAreQueued() {
        val h = Harness(WsAudioFormat.PCM16)
        h.open()
        for (i in 0 until 3) h.transport.handleBinary(pcmFrame(i))
        assertArrayEquals(pcmFrame(0), h.transport.pollPlaybackPcm(0))
    }

    @Test
    fun clearEventFlushesQueueAndPartialFrame() {
        val h = Harness(WsAudioFormat.PCM16)
        h.open()
        for (i in 0 until 4) h.transport.handleBinary(pcmFrame(i))
        h.transport.handleBinary(ByteArray(100)) // partial
        h.transport.handleText("""{"event":"clear"}""")
        assertEquals(0, h.transport.playbackQueueSize)
        // The partial must not leak into the next frame.
        h.transport.handleBinary(pcmFrame(9))
        h.now += 60
        assertArrayEquals(pcmFrame(9), h.transport.pollPlaybackPcm(0))
        assertTrue(h.closedReasons.isEmpty())
    }

    @Test
    fun hangupEventInvokesOnClosedOnceAndClosesSocket() {
        val h = Harness(WsAudioFormat.PCM16)
        h.open()
        h.transport.handleText("""{"event":"hangup"}""")
        h.transport.handleClosed(1000)
        assertEquals(listOf("server_hangup"), h.closedReasons)
        assertEquals(1000, h.socket.closedWith)
    }

    @Test
    fun socketCloseAndFailureEndTheCall() {
        val a = Harness(WsAudioFormat.PCM16)
        a.open()
        a.transport.handleClosed(1006)
        assertEquals(listOf("media_closed_1006"), a.closedReasons)

        val b = Harness(WsAudioFormat.PCM16)
        b.open()
        b.transport.handleFailure(java.io.IOException("wss://secret/TOKEN"))
        assertEquals(1, b.closedReasons.size)
        assertFalse(b.closedReasons[0].contains("TOKEN"))
    }

    @Test
    fun localStopDoesNotReportClosed() {
        val h = Harness(WsAudioFormat.PCM16)
        h.open()
        h.transport.stop()
        h.transport.handleClosed(1000)
        assertTrue(h.closedReasons.isEmpty())
    }

    @Test
    fun sendPcmFramePassesThrough8kPcm16() {
        val h = Harness(WsAudioFormat.PCM16)
        h.open()
        val f = pcmFrame(5)
        h.transport.sendPcmFrame(f, 320, 8000)
        assertEquals(1, h.socket.binary.size)
        assertArrayEquals(f, h.socket.binary[0])
        assertEquals(1L, h.transport.txFrameCount)
    }

    @Test
    fun sendPcmFrameDownsamples16kTo8k() {
        val h = Harness(WsAudioFormat.PCM16)
        h.open()
        h.transport.sendPcmFrame(ByteArray(640), 640, 16000)
        assertEquals(320, h.socket.binary[0].size)
    }

    @Test
    fun sendPcmFrameEncodesUlaw160() {
        val h = Harness(WsAudioFormat.ULAW)
        h.open()
        h.transport.sendPcmFrame(ByteArray(640), 640, 16000)
        h.transport.sendPcmFrame(ByteArray(320), 320, 8000)
        assertEquals(listOf(160, 160), h.socket.binary.map { it.size })
        assertTrue(h.socket.binary[1].all { it == 0xFF.toByte() })
    }

    @Test
    fun sendPcmFrameUsesOnlyFirstLengthBytes() {
        val h = Harness(WsAudioFormat.PCM16)
        h.open()
        h.transport.sendPcmFrame(ByteArray(1000), 320, 8000)
        assertEquals(320, h.socket.binary[0].size)
    }

    @Test
    fun sendSilenceSendsPacedFrames() {
        val h = Harness(WsAudioFormat.ULAW)
        h.open()
        h.transport.sendSilence(100) { true }
        assertEquals(5, h.socket.binary.size)
        assertTrue(h.socket.binary.all { it.size == 160 && it.all { b -> b == 0xFF.toByte() } })
    }

    @Test
    fun sendSilenceBeforeTheSocketIsOpenKeepsPacingInsteadOfReturningAtOnce() {
        val h = Harness(WsAudioFormat.PCM16)
        assertTrue(h.transport.start()) // no beginMedia: no socket yet
        val startedAt = h.now

        h.transport.sendSilence(100) { true }

        assertEquals(0, h.socket.binary.size)
        assertEquals(100L, h.now - startedAt) // slept 5 x 20 ms through the injected sleeper
    }

    @Test
    fun sendSilenceAfterCloseAlsoPacesAndSendsNothing() {
        val h = Harness(WsAudioFormat.PCM16)
        h.open()
        h.transport.handleClosed(1006)
        val startedAt = h.now

        h.transport.sendSilence(60) { true }

        assertEquals(0, h.socket.binary.size)
        assertEquals(60L, h.now - startedAt)
    }

    @Test
    fun stalledSocketDropsFramesInsteadOfQueueingForever() {
        val h = Harness(WsAudioFormat.PCM16)
        h.open()
        h.socket.queued = 1_000_000
        h.transport.sendPcmFrame(pcmFrame(0), 320, 8000)
        assertEquals(0, h.socket.binary.size)
    }

    @Test
    fun statsTrackReceiveTime() {
        val h = Harness(WsAudioFormat.PCM16)
        h.open()
        h.now = 5_000
        h.transport.handleBinary(pcmFrame(0))
        assertEquals(5_000L, h.transport.lastReceivedTimeMs)
        assertEquals("format=pcm16 chunk=320", h.transport.firstRxInfo)
    }

    @Test
    fun lastReceivedTracksWallClockWhileOpenSoAgentSilenceIsNotATimeout() {
        val h = Harness(WsAudioFormat.PCM16)
        h.open()
        h.now = 90_000
        assertEquals(90_000L, h.transport.lastReceivedTimeMs)
    }

    @Test
    fun stopBeforeOpenFailureReportsNothing() {
        val h = Harness(WsAudioFormat.PCM16)
        h.transport.start()
        h.transport.stop() // releases the open wait
        h.transport.beginMedia { true }
        assertTrue(h.closedReasons.isEmpty())
    }

    @Test
    fun onClosedIsDeliveredThroughTheCallbackExecutor() {
        val queued = mutableListOf<Runnable>()
        val closed = mutableListOf<String>()
        val t = WsMediaTransport(
            mediaUrl = "wss://example.invalid/x",
            format = WsAudioFormat.PCM16,
            onClosed = { closed += it },
            socketFactory = { _, _ -> FakeSocket() },
            callbackExecutor = java.util.concurrent.Executor { queued += it },
            log = {},
        )
        t.start()
        t.handleOpen()
        t.beginMedia { true }
        t.handleClosed(1006)
        assertTrue(closed.isEmpty()) // not inline
        queued.forEach { it.run() }
        assertEquals(listOf("media_closed_1006"), closed)
    }

    @Test
    fun stopRacingWithConnectCancelsTheNewSocket() {
        val socket = FakeSocket()
        lateinit var t: WsMediaTransport
        t = WsMediaTransport(
            mediaUrl = "wss://example.invalid/x",
            format = WsAudioFormat.PCM16,
            onClosed = {},
            socketFactory = { _, _ -> t.stop(); socket },
            callbackExecutor = java.util.concurrent.Executor { it.run() },
            log = {},
        )
        t.start()
        t.beginMedia { true }
        assertTrue(socket.cancelled)
    }

    @Test
    fun firstRxInfoIsSetFromAPartialChunk() {
        val h = Harness(WsAudioFormat.PCM16)
        h.open()
        h.transport.handleBinary(ByteArray(100))
        assertEquals("format=pcm16 chunk=100", h.transport.firstRxInfo)
    }

    @Test
    fun stopCancelsSocketWhosePeerDoesNotAcknowledgeTheClose() {
        val h = Harness(WsAudioFormat.PCM16)
        h.open()
        h.transport.stop()
        assertEquals(1000, h.socket.closedWith)
        assertFalse(h.socket.cancelled)
        val (delay, task) = h.scheduled.single()
        assertEquals(WsMediaTransport.STOP_CANCEL_AFTER_MS, delay)
        task()
        assertTrue(h.socket.cancelled)
    }

    @Test
    fun stopDoesNotCancelSocketThatClosedInTime() {
        val h = Harness(WsAudioFormat.PCM16)
        h.open()
        h.transport.stop()
        h.transport.handleClosed(1000)
        h.scheduled.single().second()
        assertFalse(h.socket.cancelled)
    }

    @Test
    fun dispatcherCountsAreLoggedAtConnectAndOnTimeout() {
        val h = Harness(WsAudioFormat.PCM16)
        h.onConnect = { h.now += 15_000 }
        h.transport.start()
        assertFalse(h.transport.beginMedia { true })
        val stats = "media: dispatcher control running=1 queued=0 | media running=0 queued=0"
        assertEquals(2, h.logs.count { it == stats })
    }

    @Test
    fun openTimeoutDefaultsToFifteenSeconds() {
        assertEquals(15_000L, WsMediaTransport.OPEN_TIMEOUT_MS)
    }

    @Test
    fun logsConnectingWithHostOnly() {
        val h = Harness(WsAudioFormat.ULAW)
        h.onConnect = { h.transport.handleOpen(101) }
        h.transport.start()
        h.transport.beginMedia { true }
        assertTrue(h.logs.contains("media: connecting to host example.invalid (format=ulaw)"))
    }

    @Test
    fun timeoutWithNeverOpeningSocketIsLoggedAndFailsTheCall() {
        val h = Harness(WsAudioFormat.PCM16)
        h.onConnect = { h.now += 15_000 } // time passes; the upgrade never answers
        h.transport.start()
        assertFalse(h.transport.beginMedia { true })
        assertTrue(h.logs.contains("media: no handshake response after 15000 ms (timeout)"))
        assertEquals(listOf("media_open_failed"), h.closedReasons)
        assertTrue(h.socket.cancelled)
    }

    @Test
    fun openLogCarriesElapsedTimeAndHttpCode() {
        val h = Harness(WsAudioFormat.PCM16)
        h.onConnect = { h.now += 800; h.transport.handleOpen(101) }
        h.transport.start()
        assertTrue(h.transport.beginMedia { true })
        assertTrue(h.logs.contains("media: open after 800 ms (HTTP 101)"))
    }

    @Test
    fun failureLogHasClassAndHttpCodeButNoMessage() {
        val h = Harness(WsAudioFormat.PCM16)
        h.onConnect = { h.now += 300; h.transport.handleFailure(java.io.IOException("wss://secret/TOKEN"), 403) }
        h.transport.start()
        assertFalse(h.transport.beginMedia { true })
        assertTrue(h.logs.contains("media: failure after 300 ms: IOException (HTTP 403)"))
    }

    @Test
    fun closeBeforeOpenIsLogged() {
        val h = Harness(WsAudioFormat.PCM16)
        h.onConnect = { h.now += 50; h.transport.handleClosed(1006) }
        h.transport.start()
        assertFalse(h.transport.beginMedia { true })
        assertTrue(h.logs.contains("media: closed before open after 50 ms, code 1006"))
    }

    @Test
    fun firstRxAndTxFramesAreLoggedOnce() {
        val h = Harness(WsAudioFormat.PCM16)
        h.onConnect = { h.transport.handleOpen(101) }
        h.transport.start()
        h.transport.beginMedia { true }
        h.now += 120
        h.transport.handleBinary(pcmFrame(0))
        h.transport.handleBinary(pcmFrame(1))
        h.now += 30
        h.transport.sendPcmFrame(pcmFrame(0), 320, 8000)
        h.transport.sendPcmFrame(pcmFrame(1), 320, 8000)
        assertEquals(listOf("media: first rx frame after 120 ms"), h.logs.filter { it.contains("first rx frame") })
        assertEquals(listOf("media: first tx frame after 150 ms"), h.logs.filter { it.contains("first tx") })
    }

    @Test
    fun logsNeverContainPathOrToken() {
        val h = Harness(WsAudioFormat.PCM16)
        h.onConnect = { h.transport.handleOpen(101) }
        h.transport.start()
        h.transport.beginMedia { true }
        h.transport.handleBinary(pcmFrame(0))
        h.transport.sendPcmFrame(pcmFrame(0), 320, 8000)
        h.transport.handleFailure(java.io.IOException("wss://example.invalid/opaque/TOKEN"), null)
        h.transport.handleClosed(1006)
        h.logs.forEach {
            assertFalse(it, it.contains("TOKEN") || it.contains("opaque"))
        }
    }

    private fun constPcm(value: Int, samples: Int = 160): ByteArray {
        val out = ByteArray(samples * 2)
        for (i in 0 until samples) {
            out[i * 2] = (value and 0xFF).toByte()
            out[i * 2 + 1] = ((value shr 8) and 0xFF).toByte()
        }
        return out
    }

    @Test
    fun rmsOfConstantAndSilentFrames() {
        assertEquals(0, WsMediaTransport.pcmRms(ByteArray(320)))
        assertEquals(1000, WsMediaTransport.pcmRms(constPcm(1000)))
        assertEquals(1000, WsMediaTransport.pcmRms(constPcm(-1000)))
    }

    @Test
    fun windowLineSummarisesRxAndTxAfterFiveSeconds() {
        val h = Harness(WsAudioFormat.PCM16)
        h.onConnect = { h.transport.handleOpen(101) }
        h.transport.start()
        h.transport.beginMedia { true }
        h.logs.clear()

        h.transport.handleBinary(constPcm(0))      // silent frame
        h.transport.handleBinary(constPcm(1000))
        h.transport.handleBinary(constPcm(3000))
        h.transport.sendPcmFrame(constPcm(200), 320, 8000)
        h.transport.sendPcmFrame(constPcm(400), 320, 8000)
        h.transport.handleText("""{"event":"clear"}""")
        assertTrue(h.logs.none { it.contains("rx frames=") }) // window not over yet

        h.now += 5_000
        h.transport.handleBinary(constPcm(2000)) // closes the window (counted in it)
        val line = h.logs.single { it.contains("rx frames=") }
        assertEquals(
            "media: rx frames=4 rms avg=1500 max=3000 nonzeroFrames=3 | tx frames=2 rms avg=300 max=400 | " +
                "rxBytes=1280 lastFrameBytes=320 textMsgs=1",
            line,
        )

        // The window was reset.
        h.now += 5_000
        h.transport.sendPcmFrame(constPcm(100), 320, 8000)
        assertTrue(h.logs.last().startsWith("media: rx frames=0 rms avg=0 max=0 nonzeroFrames=0 | tx frames=1 rms avg=100"))
    }

    @Test
    fun ulawRxRmsIsMeasuredAfterDecoding() {
        val h = Harness(WsAudioFormat.ULAW)
        h.onConnect = { h.transport.handleOpen(101) }
        h.transport.start()
        h.transport.beginMedia { true }
        val ulaw = com.callagent.gateway.phonegateway.UlawCodec.encode(constPcm(2000))
        assertEquals(160, ulaw.size)
        h.transport.handleBinary(ulaw)
        h.now += 5_000
        h.transport.handleBinary(ByteArray(160) { 0xFF.toByte() })
        val line = h.logs.single { it.contains("rx frames=") }
        val avg = Regex("rms avg=(\\d+)").find(line)!!.groupValues[1].toInt()
        assertTrue(line, avg in 900..1100) // (2000ish + 0) / 2
        assertTrue(line, line.contains("nonzeroFrames=1"))
    }

    @Test
    fun firstBinaryLogsLengthAndSixteenBytesOnly() {
        val h = Harness(WsAudioFormat.PCM16)
        h.onConnect = { h.transport.handleOpen(101) }
        h.transport.start()
        h.transport.beginMedia { true }
        h.transport.handleBinary(ByteArray(320) { it.toByte() })
        h.transport.handleBinary(ByteArray(320) { 9 })
        val lines = h.logs.filter { it.contains("first rx binary") }
        assertEquals(
            listOf("media: first rx binary len=320 hex=00 01 02 03 04 05 06 07 08 09 0a 0b 0c 0d 0e 0f"),
            lines,
        )
        assertTrue(h.logs.none { it.contains("example.invalid/") || it.contains("TOKEN") })
    }

    @Test
    fun textEventsAreLoggedByKnownNameOnly() {
        val h = Harness(WsAudioFormat.PCM16)
        h.onConnect = { h.transport.handleOpen(101) }
        h.transport.start()
        h.transport.beginMedia { true }
        h.transport.handleText("""{"event":"clear"}""")
        h.transport.handleText("""{"event":"secret-run-123"}""")
        h.transport.handleText("not json")
        val events = h.logs.filter { it.startsWith("media: text event=") }
        assertEquals(
            listOf("media: text event=clear", "media: text event=other", "media: text event=other"),
            events,
        )
    }
}
