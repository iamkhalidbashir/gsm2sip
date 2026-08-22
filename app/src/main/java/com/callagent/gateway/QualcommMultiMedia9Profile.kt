package com.callagent.gateway

internal object QualcommMultiMedia9Profile {
    val requiredControls = listOf(
        "MultiMedia9 Mixer VOC_REC_DL",
        "Incall_Music Audio Mixer MultiMedia9",
        "Incall_Music_2 Audio Mixer MultiMedia9",
        "VoiceMMode1_Tx Mixer TX_CDC_DMA_TX_3_MMode1",
        "VoiceMMode1_Tx Mixer PROXY_TX_MMode1",
        "VoiceMMode1_Tx Mixer AFE_PCM_TX_MMode1",
        "TX_AIF1_CAP Mixer DEC2",
        "TX_AIF1_CAP Mixer DEC3",
        "ADC1_MIXER Switch",
        "ADC2_MIXER Switch",
        "PRI_MI2S_RX_Voice Mixer VoiceMMode1",
        "SPK Active",
    )

    private val stateControls = requiredControls + listOf(
        "MultiMedia9 Mixer VOC_REC_UL",
        "Incall_Music Audio Mixer MultiMedia1",
        "Incall_Music Audio Mixer MultiMedia2",
    )

    private const val MIC_OFF =
        "tinymix 'VoiceMMode1_Tx Mixer TX_CDC_DMA_TX_3_MMode1' 0 0 2>/dev/null; " +
        "tinymix 'TX_AIF1_CAP Mixer DEC2' 0 2>/dev/null; " +
        "tinymix 'TX_AIF1_CAP Mixer DEC3' 0 2>/dev/null; " +
        "tinymix 'ADC1_MIXER Switch' 0 2>/dev/null; " +
        "tinymix 'ADC2_MIXER Switch' 0 2>/dev/null"

    private const val INJECTION_ON =
        "tinymix 'Incall_Music Audio Mixer MultiMedia1' 1 0 2>/dev/null; " +
        "tinymix 'Incall_Music Audio Mixer MultiMedia2' 1 0 2>/dev/null; " +
        "tinymix 'Incall_Music Audio Mixer MultiMedia9' 1 0 2>/dev/null; " +
        "tinymix 'Incall_Music_2 Audio Mixer MultiMedia9' 1 0 2>/dev/null"

    private const val SPEAKER_OFF =
        "tinymix 'PRI_MI2S_RX_Voice Mixer VoiceMMode1' 0 0 2>/dev/null; " +
        "tinymix 'SPK Active' 0 2>/dev/null"

    private const val FRAMEWORK_PROXY_ON =
        "tinymix 'VoiceMMode1_Tx Mixer PROXY_TX_MMode1' 1 0 2>/dev/null; " +
        "tinymix 'VoiceMMode1_Tx Mixer AFE_PCM_TX_MMode1' 1 0 2>/dev/null; " +
        "tinymix 'AFE_PCM_RX_Voice Mixer VoiceMMode1' 1 0 2>/dev/null"

    private const val FRAMEWORK_PROXY_OFF =
        "tinymix 'VoiceMMode1_Tx Mixer PROXY_TX_MMode1' 0 0 2>/dev/null; " +
        "tinymix 'VoiceMMode1_Tx Mixer AFE_PCM_TX_MMode1' 0 0 2>/dev/null; " +
        "tinymix 'AFE_PCM_RX_Voice Mixer VoiceMMode1' 0 0 2>/dev/null"

    fun create(captureEndpoint: PcmEndpoint) = DeviceProfile(
        name = "Qualcomm MultiMedia9 voice",
        mixerSetupCmd =
            "tinymix 'MultiMedia9 Mixer VOC_REC_DL' 1 0 2>/dev/null; " +
                "$FRAMEWORK_PROXY_OFF; $SPEAKER_OFF",
        mixerRestoreCmd =
            "tinymix 'MultiMedia9 Mixer VOC_REC_DL' 0 0 2>/dev/null; " +
            "tinymix 'MultiMedia9 Mixer VOC_REC_UL' 0 0 2>/dev/null; " +
            "tinymix 'Incall_Music Audio Mixer MultiMedia1' 0 0 2>/dev/null; " +
            "tinymix 'Incall_Music Audio Mixer MultiMedia2' 0 0 2>/dev/null; " +
            "tinymix 'Incall_Music Audio Mixer MultiMedia9' 0 0 2>/dev/null; " +
            "tinymix 'Incall_Music_2 Audio Mixer MultiMedia9' 0 0 2>/dev/null; " +
            "$FRAMEWORK_PROXY_OFF; " +
            "tinymix 'VoiceMMode1_Tx Mixer TX_CDC_DMA_TX_3_MMode1' 1 0 2>/dev/null; " +
            "tinymix 'TX_AIF1_CAP Mixer DEC2' 1 2>/dev/null; " +
            "tinymix 'TX_AIF1_CAP Mixer DEC3' 1 2>/dev/null; " +
            "tinymix 'ADC1_MIXER Switch' 1 2>/dev/null; " +
            "tinymix 'ADC2_MIXER Switch' 1 2>/dev/null; " +
            "tinymix 'PRI_MI2S_RX_Voice Mixer VoiceMMode1' 1 0 2>/dev/null; " +
            "tinymix 'SPK Active' 1 2>/dev/null",
        mixerIncallMusicCmd = "$SPEAKER_OFF; $INJECTION_ON",
        mixerDiagGrep =
            "tinymix 2>&1 | grep -iE '(MultiMedia9|Incall_Music|VoiceMMode1_Tx|PROXY_TX|AFE_PCM|TX_AIF1_CAP|ADC[12]_MIXER|Voice Tx Mute|PRI_MI2S_RX_Voice|SPK Active)'",
        musicVolPercent = 100,
        captureGain = 4,
        playbackGain = 1,
        noiseGateThreshold = 50,
        echoGateThreshold = 300,
        doubleTalkRatio = 1.5f,
        requireSpeakerMode = true,
        incallMusicParam = "incall_music_enabled",
        voiceDownlinkWorks = true,
        voiceCallVolPercent = 0,
        playbackUsage = -1,
        preferIncallMusicUplink = true,
        routeChangeDelayMs = 200,
        appopsPropagationMs = 300,
        synchronousMixerSetup = true,
        mixerStateControls = stateControls,
        mixerPreCallCmd = "$FRAMEWORK_PROXY_OFF; $SPEAKER_OFF",
        mixerFrameworkPlaybackCmd = "",
        captureTapEnableCmd = "tinymix 'MultiMedia9 Mixer VOC_REC_DL' 1 0 2>/dev/null",
        captureTapReadbackCmd = "tinymix 'MultiMedia9 Mixer VOC_REC_DL' 2>/dev/null",
        captureTapDisableCmd = "tinymix 'MultiMedia9 Mixer VOC_REC_DL' 0 0 2>/dev/null",
        directCapture = PcmCaptureConfig(
            card = captureEndpoint.card,
            device = captureEndpoint.device,
            channels = 1,
            rate = 8000,
            bits = 16,
        ),
        directPlayback = null,
    )
}
