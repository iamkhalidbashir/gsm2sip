package com.callagent.gateway.rtp

import com.callagent.gateway.PcmPlaybackConfig
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectPcmPlaybackCommandsTest {
    @Test
    fun startsTinyplayOnOwnedFifoAndSupportsDeterministicStop() {
        val config = PcmPlaybackConfig(card = 3, device = 7, channels = 2, rate = 8000, bits = 16)
        val start = DirectPcmPlaybackCommands.start(
            binary = "/system/bin/tinyplay",
            fifoPath = "/data/user/0/gateway/cache/playback.fifo",
            logPath = "/data/user/0/gateway/cache/playback.log",
            uid = 10292,
            config = config,
        )
        val stop = DirectPcmPlaybackCommands.stop(
            processId = 1234,
            fifoPath = "/data/user/0/gateway/cache/playback.fifo",
            logPath = "/data/user/0/gateway/cache/playback.log",
        )

        assertTrue(start.contains("mkfifo"))
        assertTrue(start.contains("-D 3 -d 7"))
        assertTrue(start.contains("READY:\$playback_pid"))
        assertTrue(stop.contains("kill \"1234\""))
        assertTrue(stop.contains("kill -9 \"1234\""))
    }
}
