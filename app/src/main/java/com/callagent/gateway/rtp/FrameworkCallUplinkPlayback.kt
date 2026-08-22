package com.callagent.gateway.rtp

import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import java.io.Closeable
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal interface CallUplinkBridge {
    fun activatePstnCallMode()
    fun restoreAudioMode()
    fun audioMode(): Int
    fun isPstnCallAudioInterceptable(): Boolean
    fun createTrack(sampleRate: Int): CallUplinkTrack
}

internal interface CallUplinkTrack {
    val initialized: Boolean
    val trackState: Int
    val playState: Int
    val outputDevice: Int
    val halHeadPosition: Long
    val underrunCount: Int
    fun play()
    fun write(pcm: ByteArray): Int
    fun stop()
    fun release()
}

internal class FrameworkCallUplinkPlayback(
    private val bridge: CallUplinkBridge,
    private val outputRate: Int,
) : Closeable {
    private var track: CallUplinkTrack? = null
    private var failure = ""
    private var audioModeBefore = -1
    private var audioModeAfter = -1
    private var interceptable = false
    private var trackInitialized = false
    private var trackState = -1
    private var playState = -1
    private var outputDevice = 0
    private var halHeadPosition = 0L
    private var underrunCount = 0
    private var writeCalls = 0L
    private var requestedBytes = 0L
    private var acceptedBytes = 0L
    private var shortWrites = 0L
    private var failedWrites = 0L
    private var acceptedSamples = 0L
    private var acceptedSquareSum = 0.0
    private var acceptedPeak = 0

    fun start(): Boolean {
        return try {
            audioModeBefore = bridge.audioMode()
            bridge.activatePstnCallMode()
            audioModeAfter = bridge.audioMode()
            interceptable = bridge.isPstnCallAudioInterceptable()
            if (!interceptable) {
                failure = "PSTN call audio is not interceptable"
                bridge.restoreAudioMode()
                false
            } else {
                val candidate = bridge.createTrack(outputRate)
                trackInitialized = candidate.initialized
                trackState = candidate.trackState
                if (!candidate.initialized) {
                    candidate.release()
                    failure = "Call uplink AudioTrack is uninitialized"
                    bridge.restoreAudioMode()
                    false
                } else {
                    candidate.play()
                    playState = candidate.playState
                    outputDevice = candidate.outputDevice
                    track = candidate
                    true
                }
            }
        } catch (error: ReflectiveOperationException) {
            recordFailure(error)
            bridge.restoreAudioMode()
            false
        } catch (error: RuntimeException) {
            recordFailure(error)
            bridge.restoreAudioMode()
            false
        }
    }

    @Synchronized
    fun write(monoPcm: ByteArray, inputRate: Int): Boolean {
        val activeTrack = track ?: run {
            failure = "Call uplink AudioTrack is not active"
            failedWrites++
            return false
        }
        val converted = PcmPlaybackConverter.convert(
            monoPcm = monoPcm,
            inputRate = inputRate,
            outputRate = outputRate,
            outputChannels = 1,
        )
        writeCalls++
        requestedBytes += converted.size
        return try {
            val written = activeTrack.write(converted)
            val accepted = written.coerceIn(0, converted.size)
            recordAcceptedPcm(converted, accepted)
            if (written == converted.size) {
                true
            } else {
                if (written >= 0) shortWrites++ else failedWrites++
                failure = "Call uplink AudioTrack short write: $written/${converted.size}"
                false
            }
        } catch (error: RuntimeException) {
            failedWrites++
            recordFailure(error)
            false
        }
    }

    fun failureLog(): String = failure

    @Synchronized
    fun routeLog(): String {
        val activeTrack = track
        val activeHead = activeTrack?.halHeadPosition ?: halHeadPosition
        val activeUnderruns = activeTrack?.underrunCount ?: underrunCount
        return "audioModeBefore=$audioModeBefore audioModeAfter=$audioModeAfter " +
            "interceptable=$interceptable trackInitialized=$trackInitialized trackState=$trackState " +
            "playState=$playState outputDevice=$outputDevice halHeadPosition=$activeHead " +
            "underruns=$activeUnderruns playRouted=${outputDevice == TELEPHONY_TX_DEVICE}"
    }

    @Synchronized
    fun telemetryLog(): String {
        val rms = if (acceptedSamples == 0L) {
            0
        } else {
            sqrt(acceptedSquareSum / acceptedSamples).roundToInt()
        }
        return "writes=$writeCalls requestedBytes=$requestedBytes acceptedBytes=$acceptedBytes " +
            "shortWrites=$shortWrites failedWrites=$failedWrites pcmRms=$rms pcmPeak=$acceptedPeak"
    }

    @Synchronized
    override fun close() {
        val activeTrack = track ?: return
        track = null
        try {
            activeTrack.stop()
        } catch (_: IllegalStateException) {}
        activeTrack.release()
    }

    fun releaseRoute() {
        bridge.restoreAudioMode()
    }

    private fun recordFailure(error: Exception) {
        failure = "${error.javaClass.simpleName}: ${error.message.orEmpty()}"
    }

    private fun recordAcceptedPcm(pcm: ByteArray, byteCount: Int) {
        acceptedBytes += byteCount
        var offset = 0
        while (offset + 1 < byteCount) {
            val sample = (
                (pcm[offset + 1].toInt() shl 8) or
                    (pcm[offset].toInt() and 0xFF)
                ).toShort().toInt()
            acceptedSquareSum += sample.toDouble() * sample
            acceptedPeak = maxOf(acceptedPeak, abs(sample))
            acceptedSamples++
            offset += 2
        }
    }

    companion object {
        private const val TELEPHONY_TX_DEVICE = 18

        fun create(context: Context, outputRate: Int): FrameworkCallUplinkPlayback =
            FrameworkCallUplinkPlayback(
                bridge = AndroidCallUplinkBridge(
                    context.getSystemService(AudioManager::class.java),
                ),
                outputRate = outputRate,
            )
    }
}

private class AndroidCallUplinkBridge(
    private val audioManager: AudioManager,
) : CallUplinkBridge {
    private var previousMode: Int? = null

    override fun activatePstnCallMode() {
        if (previousMode == null) {
            previousMode = audioManager.mode
        }
        audioManager.mode = PSTN_REDIRECT_MODE
    }

    override fun restoreAudioMode() {
        val mode = previousMode ?: return
        previousMode = null
        audioManager.mode = mode
    }

    private companion object {
        const val PSTN_REDIRECT_MODE = 5
    }

    override fun audioMode(): Int = audioManager.mode

    override fun isPstnCallAudioInterceptable(): Boolean =
        AudioManager::class.java
            .getMethod("isPstnCallAudioInterceptable")
            .invoke(audioManager) as Boolean

    override fun createTrack(sampleRate: Int): CallUplinkTrack {
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val track = AudioManager::class.java
            .getMethod("getCallUplinkInjectionAudioTrack", AudioFormat::class.java)
            .invoke(audioManager, format) as AudioTrack
        return AndroidCallUplinkTrack(track)
    }
}

private class AndroidCallUplinkTrack(
    private val track: AudioTrack,
) : CallUplinkTrack {
    override val initialized: Boolean
        get() = track.state == AudioTrack.STATE_INITIALIZED

    override val trackState: Int
        get() = track.state

    override val playState: Int
        get() = track.playState

    override val outputDevice: Int
        get() = track.routedDevice?.type ?: 0

    override val halHeadPosition: Long
        get() = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL

    override val underrunCount: Int
        get() = track.underrunCount

    override fun play() = track.play()

    override fun write(pcm: ByteArray): Int =
        track.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)

    override fun stop() = track.stop()

    override fun release() = track.release()
}
