package com.callagent.gateway.bridge

import com.callagent.gateway.gsm.CallAudioSetupPolicy
import com.callagent.gateway.rtp.PlaybackContentSource
import com.callagent.gateway.rtp.RtpPacket

internal sealed interface DiallerActiveRtpPlan {
    object StartNormalSipBridge : DiallerActiveRtpPlan
    object StartWave1LoopbackTone : DiallerActiveRtpPlan

    companion object {
        fun select(
            diallerInitiated: Boolean,
            playbackContentSource: PlaybackContentSource,
        ): DiallerActiveRtpPlan = if (
            diallerInitiated && playbackContentSource === PlaybackContentSource.Wave1LocalTone
        ) {
            StartWave1LoopbackTone
        } else {
            StartNormalSipBridge
        }
    }
}

internal object Wave1LoopbackRtpEndpoint {
    const val remoteAddress = "127.0.0.1"
    const val remotePort = 9
    const val payloadType = RtpPacket.PT_PCMA
}

internal object Wave2AudioSetupPlan {
    fun select(diallerPlan: DiallerActiveRtpPlan): CallAudioSetupPolicy =
        if (diallerPlan === DiallerActiveRtpPlan.StartWave1LoopbackTone) {
            CallAudioSetupPolicy.Wave2ProbeLike
        } else {
            CallAudioSetupPolicy.Normal
        }
}

internal data class DiallerExecutionMode(
    val playbackContentSource: PlaybackContentSource,
    val diallerPlan: DiallerActiveRtpPlan,
    val audioSetupPolicy: CallAudioSetupPolicy,
) {
    companion object {
        fun select(
            isDebug: Boolean,
            wave1LocalToneEnabled: Boolean,
            wave2SipAudioEnabled: Boolean,
            wave2MicIsolationEnabled: Boolean = false,
            wave2ReceiverIsolationEnabled: Boolean = false,
            diallerInitiated: Boolean,
        ): DiallerExecutionMode {
            require(!isDebug || !(wave1LocalToneEnabled && wave2SipAudioEnabled)) {
                "wave1LocalTone and wave2SipAudio are mutually exclusive debug modes"
            }
            val playbackContentSource = PlaybackContentSource.select(
                isDebug = isDebug,
                wave1Enabled = wave1LocalToneEnabled,
            )
            val diallerPlan = DiallerActiveRtpPlan.select(
                diallerInitiated = diallerInitiated,
                playbackContentSource = playbackContentSource,
            )
            val audioSetupPolicy = if (
                isDebug && wave2SipAudioEnabled
            ) {
                CallAudioSetupPolicy.Wave2SipCapture(
                    physicalMicIsolationEnabled = wave2MicIsolationEnabled,
                    localReceiverIsolationEnabled = wave2ReceiverIsolationEnabled,
                )
            } else if (
                isDebug && diallerInitiated && wave1LocalToneEnabled
            ) {
                CallAudioSetupPolicy.Wave2ProbeLike
            } else {
                CallAudioSetupPolicy.Normal
            }
            return DiallerExecutionMode(playbackContentSource, diallerPlan, audioSetupPolicy)
        }
    }
}
