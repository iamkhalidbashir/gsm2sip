package com.callagent.gateway.rtp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.file.Files

class GrowingPcmFileReaderTest {
    @Test
    fun skipsHeaderAndReadsOneCompletePcmFrame() {
        val file = Files.createTempFile("gsm2sip-capture", ".wav").toFile()
        file.writeBytes(byteArrayOf(1, 2, 3, 4, 10, 11, 12, 13))

        GrowingPcmFileReader(file, headerBytes = 4).use { reader ->
            assertArrayEquals(
                byteArrayOf(10, 11, 12, 13),
                reader.readFrame(frameBytes = 4) { true },
            )
        }
        file.delete()
    }

    @Test
    fun returnsNullWhenCaptureFileStopsGrowing() {
        val file = Files.createTempFile("gsm2sip-stalled-capture", ".wav").toFile()
        file.writeBytes(byteArrayOf(1, 2, 3, 4, 10, 11))

        GrowingPcmFileReader(file, headerBytes = 4, idleTimeoutMs = 10, pollIntervalMs = 1).use { reader ->
            assertEquals(null, reader.readFrame(frameBytes = 4) { true })
        }
        file.delete()
    }
}
