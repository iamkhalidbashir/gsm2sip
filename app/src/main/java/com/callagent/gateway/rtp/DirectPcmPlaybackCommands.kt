package com.callagent.gateway.rtp

import com.callagent.gateway.PcmPlaybackConfig

internal object DirectPcmPlaybackCommands {
    fun start(
        binary: String,
        fifoPath: String,
        logPath: String,
        uid: Int,
        config: PcmPlaybackConfig,
    ): String =
        "rm -f ${shellQuote(fifoPath)} ${shellQuote(logPath)}; " +
            "mkfifo ${shellQuote(fifoPath)}; " +
            "touch ${shellQuote(logPath)}; " +
            "chown $uid:$uid ${shellQuote(fifoPath)} ${shellQuote(logPath)}; " +
            "chmod 600 ${shellQuote(fifoPath)} ${shellQuote(logPath)}; " +
            "restorecon ${shellQuote(fifoPath)} ${shellQuote(logPath)} 2>/dev/null || true; " +
            "${shellQuote(binary)} ${shellQuote(fifoPath)} -D ${config.card} -d ${config.device} " +
            ">${shellQuote(logPath)} 2>&1 & playback_pid=\$!; echo \"READY:\$playback_pid\""

    fun stop(processId: Int, fifoPath: String, logPath: String): String =
        "kill \"$processId\" 2>/dev/null || true; " +
            "for i in \$(seq 1 20); do if ! kill -0 \"$processId\" 2>/dev/null; then break; fi; sleep 0.05; done; " +
            "kill -9 \"$processId\" 2>/dev/null || true; wait \"$processId\" 2>/dev/null || true; " +
            "rm -f ${shellQuote(fifoPath)} ${shellQuote(logPath)}"

    private fun shellQuote(value: String): String =
        "'${value.replace("'", "'\"'\"'")}'"
}
