package com.callagent.gateway.rtp

import android.content.Context
import android.os.Process
import android.util.Log
import com.callagent.gateway.PcmPlaybackConfig
import com.callagent.gateway.RootShell
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream

internal class DirectPcmPlayback(
    context: Context,
    private val config: PcmPlaybackConfig,
    sessionId: Int,
) : Closeable {
    private val fifoFile = File(context.cacheDir, "direct-playback-$sessionId.fifo")
    private val logFile = File(context.cacheDir, "direct-playback-$sessionId.log")
    private val frameworkPlayback = FrameworkCallUplinkPlayback.create(context, config.rate)
    private var frameworkActive = false
    private var frameworkWriteFailureLogged = false
    private var processId: Int? = null
    private var output: FileOutputStream? = null

    fun start(): Boolean {
        if (frameworkPlayback.start()) {
            frameworkActive = true
            Log.i(TAG, "Framework PSTN uplink playback started at ${config.rate}Hz; " +
                "route=${frameworkPlayback.routeLog()}")
            return true
        }
        Log.w(TAG, "Framework PSTN uplink unavailable: ${frameworkPlayback.failureLog()}")
        return startTinyplay()
    }

    private fun startTinyplay(): Boolean {
        val binary = discoverTinyplay() ?: return false
        val command = DirectPcmPlaybackCommands.start(
            binary = binary,
            fifoPath = fifoFile.path,
            logPath = logFile.path,
            uid = Process.myUid(),
            config = config,
        )
        processId = RootShell.execForOutput(command, timeoutMs = 5000)
            .lineSequence()
            .firstOrNull { it.startsWith("READY:") }
            ?.removePrefix("READY:")
            ?.toIntOrNull()
            ?: return false
        return try {
            output = FileOutputStream(fifoFile).apply {
                write(PcmWavHeader.streaming(config.channels, config.rate, config.bits))
                flush()
            }
            true
        } catch (_: Exception) {
            close()
            false
        }
    }

    fun write(monoPcm: ByteArray, inputRate: Int) {
        if (frameworkActive) {
            if (!frameworkPlayback.write(monoPcm, inputRate) && !frameworkWriteFailureLogged) {
                frameworkWriteFailureLogged = true
                Log.e(TAG, "Framework PSTN uplink write failed: ${frameworkPlayback.failureLog()}; " +
                    "route=${frameworkPlayback.routeLog()}")
            }
            return
        }
        val converted = PcmPlaybackConverter.convert(
            monoPcm = monoPcm,
            inputRate = inputRate,
            outputRate = config.rate,
            outputChannels = config.channels,
        )
        output?.write(converted)
    }

    fun failureLog(): String {
        val frameworkFailure = frameworkPlayback.failureLog()
        val tinyplayFailure = try {
            logFile.readText().trim()
        } catch (_: Exception) {
            ""
        }
        return listOf(frameworkFailure, tinyplayFailure)
            .filter(String::isNotEmpty)
            .joinToString("; ")
    }

    fun frameworkRouteLog(): String = frameworkPlayback.routeLog()

    fun usesFrameworkRoute(): Boolean = frameworkActive

    @Synchronized
    override fun close() {
        if (frameworkActive) {
            Log.i(TAG, "Framework PSTN uplink route: ${frameworkPlayback.routeLog()}")
            Log.i(TAG, "Framework PSTN uplink summary: ${frameworkPlayback.telemetryLog()}")
        }
        frameworkPlayback.close()
        frameworkActive = false
        frameworkPlayback.releaseRoute()
        try {
            output?.close()
        } catch (_: Exception) {
        }
        output = null
        val pid = processId
        processId = null
        if (pid != null) {
            RootShell.exec(
                DirectPcmPlaybackCommands.stop(pid, fifoFile.path, logFile.path),
                timeoutMs = 3000,
            )
        }
    }

    private fun discoverTinyplay(): String? {
        val paths = listOf(
            "/system/bin/gsm2sip-tinyplay",
            "/data/local/tmp/tinyplay",
            "/vendor/bin/tinyplay",
            "/system/bin/tinyplay",
        )
        val checks = paths.joinToString("; ") { "[ -x '$it' ] && echo FOUND:$it" }
        return RootShell.execForOutput(checks, timeoutMs = 3000)
            .lineSequence()
            .firstOrNull { it.startsWith("FOUND:") }
            ?.removePrefix("FOUND:")
    }

    companion object {
        private const val TAG = "DirectPcmPlayback"
    }
}
