package com.callagent.gateway.rtp

import com.callagent.gateway.PcmCaptureConfig
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectPcmCaptureCommandsTest {
    @Test
    fun failedStartupKillsCaptureProcessBeforeReturning() {
        val command = DirectPcmCaptureCommands.start(
            binary = "/system/bin/gsm2sip-tinycap",
            outputPath = "/data/user/0/gateway/cache/capture.wav",
            pidPath = "/data/user/0/gateway/cache/capture.pid",
            uid = 10292,
            config = PcmCaptureConfig(card = 0, device = 23, channels = 1, rate = 8000, bits = 16),
        )

        assertTrue(command.contains("-D 0 -d 23 -c 1 -r 8000 -b 16"))
        assertTrue(command.contains("kill \"\$capture_pid\""))
        assertTrue(command.contains("kill -9 \"\$capture_pid\""))
        assertTrue(command.contains("READY:\$capture_pid"))
    }
}
