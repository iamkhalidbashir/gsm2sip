package com.callagent.gateway.gsm

data class CallAudioSetupActions(
    val runPreCallMixer: Boolean,
    val captureMixerSnapshot: Boolean,
    val runMixerDiscovery: Boolean,
    val forceSpeakerRoute: Boolean,
    val runActiveMixer: Boolean,
    val runIncallMusicMixer: Boolean,
    val setVoiceStreamVolume: Boolean,
    val setMusicToMaximum: Boolean,
    val runDelayedCaptureTap: Boolean,
    val retainHalToggle: Boolean,
    val retainCapture: Boolean,
    val retainAudioTrack: Boolean,
    val retainTeardown: Boolean,
)

sealed interface CallAudioSetupPolicy {
    val actions: CallAudioSetupActions

    object Normal : CallAudioSetupPolicy {
        override val actions = CallAudioSetupActions(
            runPreCallMixer = true,
            captureMixerSnapshot = true,
            runMixerDiscovery = true,
            forceSpeakerRoute = true,
            runActiveMixer = true,
            runIncallMusicMixer = true,
            setVoiceStreamVolume = true,
            setMusicToMaximum = false,
            runDelayedCaptureTap = false,
            retainHalToggle = true,
            retainCapture = true,
            retainAudioTrack = true,
            retainTeardown = true,
        )
    }

    object Wave2ProbeLike : CallAudioSetupPolicy {
        override val actions = CallAudioSetupActions(
            runPreCallMixer = false,
            captureMixerSnapshot = false,
            runMixerDiscovery = false,
            forceSpeakerRoute = false,
            runActiveMixer = false,
            runIncallMusicMixer = false,
            setVoiceStreamVolume = false,
            setMusicToMaximum = true,
            runDelayedCaptureTap = false,
            retainHalToggle = true,
            retainCapture = true,
            retainAudioTrack = true,
            retainTeardown = true,
        )
    }

    object Wave2SipCapture : CallAudioSetupPolicy {
        override val actions = CallAudioSetupActions(
            runPreCallMixer = false,
            captureMixerSnapshot = false,
            runMixerDiscovery = false,
            forceSpeakerRoute = false,
            runActiveMixer = false,
            runIncallMusicMixer = false,
            setVoiceStreamVolume = false,
            setMusicToMaximum = true,
            runDelayedCaptureTap = true,
            retainHalToggle = true,
            retainCapture = true,
            retainAudioTrack = true,
            retainTeardown = true,
        )
    }
}
