package com.callagent.gateway.rtp

import com.callagent.gateway.PcmCaptureConfig

internal object DirectPcmCaptureCommands {
    fun start(
        binary: String,
        outputPath: String,
        pidPath: String,
        uid: Int,
        config: PcmCaptureConfig,
    ): String =
        "rm -f ${shellQuote(outputPath)} ${shellQuote(pidPath)}; " +
            "${shellQuote(binary)} ${shellQuote(outputPath)} -D ${config.card} -d ${config.device} " +
            "-c ${config.channels} -r ${config.rate} -b ${config.bits} >/dev/null 2>&1 & " +
            "capture_pid=\$!; echo \"\$capture_pid\" > ${shellQuote(pidPath)}; capture_ready=0; " +
            "for i in \$(seq 1 40); do " +
            "if [ -f ${shellQuote(outputPath)} ]; then " +
            "chown $uid:$uid ${shellQuote(outputPath)} ${shellQuote(pidPath)}; " +
            "chmod 600 ${shellQuote(outputPath)} ${shellQuote(pidPath)}; " +
            "restorecon ${shellQuote(outputPath)} ${shellQuote(pidPath)} 2>/dev/null || true; " +
            "capture_ready=1; break; fi; " +
            "if ! kill -0 \"\$capture_pid\" 2>/dev/null; then break; fi; sleep 0.05; done; " +
            "if [ \"\$capture_ready\" = 1 ]; then echo \"READY:\$capture_pid\"; else " +
            stopProcess("\$capture_pid") + "; rm -f ${shellQuote(outputPath)} ${shellQuote(pidPath)}; fi"

    fun stop(processId: Int, outputPath: String, pidPath: String): String =
        stopProcess(processId.toString()) +
            "; rm -f ${shellQuote(outputPath)} ${shellQuote(pidPath)}"

    private fun stopProcess(processId: String): String =
        "kill \"$processId\" 2>/dev/null || true; " +
            "for i in \$(seq 1 20); do if ! kill -0 \"$processId\" 2>/dev/null; then break; fi; sleep 0.05; done; " +
            "kill -9 \"$processId\" 2>/dev/null || true; wait \"$processId\" 2>/dev/null || true"

    private fun shellQuote(value: String): String =
        "'${value.replace("'", "'\"'\"'")}'"
}
