package com.callagent.gateway.rtp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RtpMediaTransportTest {
    private fun transport(payloadType: Int) =
        RtpMediaTransport(localPort = 10000, remoteAddr = "127.0.0.1", remotePort = 20000, payloadType = payloadType)

    private fun pcm16(samples: List<Int>): ByteArray {
        val out = ByteArray(samples.size * 2)
        samples.forEachIndexed { i, s ->
            out[i * 2] = (s and 0xFF).toByte()
            out[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun sampleAt(pcm: ByteArray, index: Int): Int =
        ((pcm[index * 2 + 1].toInt() shl 8) or (pcm[index * 2].toInt() and 0xFF)).toShort().toInt()

    @Test
    fun narrowbandPayloadTypesUseEightKilohertz() {
        // Given: the narrowband payload types.
        // When: the transport derives its sample rates.
        // Then: capture and playback run at 8 kHz.
        listOf(RtpPacket.PT_PCMA, RtpPacket.PT_PCMU).forEach { pt ->
            val t = transport(pt)
            assertEquals(8000, t.captureSampleRate)
            assertEquals(8000, t.playbackSampleRate)
        }
    }

    @Test
    fun g722PayloadTypeUsesSixteenKilohertz() {
        // Given: the wideband G.722 payload type.
        // When: the transport derives its sample rates.
        val t = transport(RtpPacket.PT_G722)

        // Then: capture and playback run at 16 kHz.
        assertEquals(16000, t.captureSampleRate)
        assertEquals(16000, t.playbackSampleRate)
    }

    @Test
    fun pcmaFrameRoundTripsThroughEncodeAndDecode() {
        // Given: a 20 ms 8 kHz frame of a low-amplitude constant.
        val t = transport(RtpPacket.PT_PCMA)
        val frame = pcm16(List(160) { 100 })

        // When: it is encoded for the wire and decoded back for playback.
        val encoded = t.encodePcm(frame, 8000)
        val decoded = t.decodePayload(encoded)

        // Then: one A-law octet per sample, decoding to the quantized value.
        assertEquals(160, encoded.size)
        assertEquals(frame.size, decoded.size)
        assertEquals(0xD3, encoded[0].toInt() and 0xFF)
        assertEquals(104, sampleAt(decoded, 0))
        assertEquals(104, sampleAt(decoded, 159))
    }

    @Test
    fun pcmaEncodeOfSixteenKilohertzCaptureDownsamplesByTwo() {
        // Given: a 20 ms 16 kHz capture frame.
        val t = transport(RtpPacket.PT_PCMA)
        val frame = pcm16(List(320) { 100 })

        // When: it is encoded for PCMA.
        val encoded = t.encodePcm(frame, 16000)

        // Then: the payload is still 160 octets (20 ms at 8 kHz).
        assertEquals(160, encoded.size)
    }

    @Test
    fun pollReturnsNullWhenNothingIsQueued() {
        // Given: no received payloads.
        val t = transport(RtpPacket.PT_PCMA)

        // When: playback polls.
        // Then: it times out with null so the caller writes silence.
        assertNull(t.pollPlaybackPcm(1))
    }

    @Test
    fun pollReturnsDecodedPcmInArrivalOrder() {
        // Given: two queued PCMA payloads.
        val t = transport(RtpPacket.PT_PCMA)
        t.enqueuePayload(byteArrayOf(0xD3.toByte()))
        t.enqueuePayload(byteArrayOf(0xD5.toByte()))

        // When: playback polls twice.
        val first = t.pollPlaybackPcm(1)!!
        val second = t.pollPlaybackPcm(1)!!

        // Then: frames come back decoded, oldest first.
        assertEquals(104, sampleAt(first, 0))
        assertEquals(8, sampleAt(second, 0))
        assertNull(t.pollPlaybackPcm(1))
    }

    @Test
    fun fullQueueDropsOldestPayload() {
        // Given: nine payloads offered to a capacity-8 jitter buffer.
        val t = transport(RtpPacket.PT_PCMA)
        for (i in 0 until 9) t.enqueuePayload(byteArrayOf(i.toByte()))

        // When: the queue is inspected and drained.
        // Then: eight remain and the oldest (value 0) was dropped.
        assertEquals(8, t.playbackQueueSize)
        assertEquals(PcmaCodec.decodeSample(1).toInt(), sampleAt(t.pollPlaybackPcm(1)!!, 0))
    }

    @Test
    fun trimKeepsNewestPayloadsUpToMax() {
        // Given: eight queued payloads.
        val t = transport(RtpPacket.PT_PCMA)
        for (i in 0 until 8) t.enqueuePayload(byteArrayOf(i.toByte()))

        // When: the playback queue is trimmed to five.
        t.trimPlaybackQueue(5)

        // Then: the three oldest are dropped.
        assertEquals(5, t.playbackQueueSize)
        assertEquals(PcmaCodec.decodeSample(3).toInt(), sampleAt(t.pollPlaybackPcm(1)!!, 0))
    }

    @Test
    fun stopClearsQueuedPlayback() {
        // Given: queued payloads and a transport that was never started.
        val t = transport(RtpPacket.PT_PCMA)
        t.enqueuePayload(byteArrayOf(1))

        // When: the transport stops.
        t.stop()

        // Then: the playback queue is empty.
        assertEquals(0, t.playbackQueueSize)
    }
}
