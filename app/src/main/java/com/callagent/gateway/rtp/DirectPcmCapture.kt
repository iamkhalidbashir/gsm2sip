package com.callagent.gateway.rtp

import android.content.Context
import android.os.Process
import com.callagent.gateway.PcmCaptureConfig
import com.callagent.gateway.RootShell
import java.io.Closeable
import java.io.File

internal class DirectPcmCapture(
    context: Context,
    private val config: PcmCaptureConfig,
    sessionId: Int,
) : Closeable {
    private val outputFile = File(context.cacheDir, "direct-capture-$sessionId.wav")
    private val pidFile = File(context.cacheDir, "direct-capture-$sessionId.pid")
    private var processId: Int? = null
    private var reader: GrowingPcmFileReader? = null

    fun start(): Boolean {
        val bin = discoverTinycap() ?: return false
        val uid = Process.myUid()
        val command = DirectPcmCaptureCommands.start(
            binary = bin,
            outputPath = outputFile.path,
            pidPath = pidFile.path,
            uid = uid,
            config = config,
        )
        processId = RootShell.execForOutput(command, timeoutMs = 5000)
            .lineSequence()
            .firstOrNull { it.startsWith("READY:") }
            ?.removePrefix("READY:")
            ?.toIntOrNull()
            ?: return false
        repeat(80) {
            if (outputFile.length() >= WAV_HEADER_BYTES) {
                reader = GrowingPcmFileReader(outputFile)
                return true
            }
            Thread.sleep(25)
        }
        close()
        return false
    }

    fun readFrame(frameBytes: Int, isRunning: () -> Boolean): ByteArray? =
        reader?.readFrame(frameBytes, isRunning)

    @Synchronized
    override fun close() {
        reader?.close()
        reader = null
        val pid = processId
        processId = null
        if (pid != null) {
            RootShell.exec(
                DirectPcmCaptureCommands.stop(pid, outputFile.path, pidFile.path),
                timeoutMs = 3000,
            )
        }
    }

    private fun discoverTinycap(): String? {
        val paths = listOf(
            "/system/bin/gsm2sip-tinycap",
            "/data/local/tmp/tinycap",
            "/vendor/bin/tinycap",
            "/system/bin/tinycap",
        )
        val checks = paths.joinToString("; ") { "[ -x '$it' ] && echo FOUND:$it" }
        return RootShell.execForOutput(checks, timeoutMs = 3000)
            .lineSequence()
            .firstOrNull { it.startsWith("FOUND:") }
            ?.removePrefix("FOUND:")
    }

    private companion object {
        const val WAV_HEADER_BYTES = 44L
    }
}
