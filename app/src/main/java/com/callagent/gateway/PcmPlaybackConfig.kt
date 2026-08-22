package com.callagent.gateway

data class PcmPlaybackConfig(
    val card: Int,
    val device: Int,
    val channels: Int,
    val rate: Int,
    val bits: Int,
)
