package com.callagent.gateway.rtp

internal object RtpSilencePayload {
    fun create(payloadType: Int): ByteArray = when (payloadType) {
        RtpPacket.PT_PCMA -> ByteArray(160) { 0xD5.toByte() }
        else -> ByteArray(160)
    }
}

internal enum class DirectCaptureExitAction {
    KeepNatAlive,
    Stop;

    companion object {
        fun select(sessionRunning: Boolean): DirectCaptureExitAction =
            if (sessionRunning) KeepNatAlive else Stop
    }
}
