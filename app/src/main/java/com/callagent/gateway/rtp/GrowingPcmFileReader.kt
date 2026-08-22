package com.callagent.gateway.rtp

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile

internal class GrowingPcmFileReader(
    file: File,
    headerBytes: Long = 44,
    private val idleTimeoutMs: Long = 1000,
    private val pollIntervalMs: Long = 5,
) : Closeable {
    private val input = RandomAccessFile(file, "r").apply { seek(headerBytes) }

    fun readFrame(frameBytes: Int, isRunning: () -> Boolean): ByteArray? {
        val frame = ByteArray(frameBytes)
        var offset = 0
        var lastProgressAt = System.nanoTime()
        while (offset < frameBytes && isRunning()) {
            val read = input.read(frame, offset, frameBytes - offset)
            if (read > 0) {
                offset += read
                lastProgressAt = System.nanoTime()
            } else {
                val idleMs = (System.nanoTime() - lastProgressAt) / 1_000_000
                if (idleMs >= idleTimeoutMs) return null
                Thread.sleep(pollIntervalMs)
            }
        }
        return frame.takeIf { offset == frameBytes }
    }

    override fun close() = input.close()
}
