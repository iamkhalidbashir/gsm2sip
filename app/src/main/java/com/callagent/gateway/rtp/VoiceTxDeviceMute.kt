package com.callagent.gateway.rtp

import android.content.Context
import com.callagent.gateway.RootShell
import java.io.File

internal enum class VoiceTxDeviceMuteOperation(val argument: String) {
    Preflight("preflight"),
    Mute("mute"),
    Restore("restore"),
}

internal object VoiceTxDeviceMuteResult {
    fun isSuccess(output: String): Boolean = output == "OK"
}

internal class VoiceTxDeviceMute(private val context: Context) {
    fun run(operation: VoiceTxDeviceMuteOperation): Boolean {
        val helper = File(context.applicationInfo.nativeLibraryDir, HELPER_NAME)
        if (!helper.isFile || !helper.canExecute()) return false
        val result = RootShell.execBounded("${helper.path} ${operation.argument}", timeoutMs = HELPER_TIMEOUT_MS)
        return result.succeeded && VoiceTxDeviceMuteResult.isSuccess(result.output)
    }

    private companion object {
        const val HELPER_NAME = "libvoice_tx_device_mute_helper.so"
        const val HELPER_TIMEOUT_MS = 8_000L
    }
}
