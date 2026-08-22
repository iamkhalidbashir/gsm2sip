package com.callagent.gateway.rtp

import com.callagent.gateway.DeviceProfile
import com.callagent.gateway.gsm.CallAudioSetupActions

internal data class CaptureTapPlan(
    val settleDelayMs: Long,
    val enableCmd: String,
    val readbackCmd: String,
    val disableCmd: String,
) {
    companion object {
        private const val ROUTE_SETTLE_DELAY_MS = 3_500L

        fun select(actions: CallAudioSetupActions, profile: DeviceProfile): CaptureTapPlan? {
            if (!actions.runDelayedCaptureTap) return null
            if (
                profile.captureTapEnableCmd.isEmpty() ||
                profile.captureTapReadbackCmd.isEmpty() ||
                profile.captureTapDisableCmd.isEmpty()
            ) {
                return null
            }
            return CaptureTapPlan(
                settleDelayMs = ROUTE_SETTLE_DELAY_MS,
                enableCmd = profile.captureTapEnableCmd,
                readbackCmd = profile.captureTapReadbackCmd,
                disableCmd = profile.captureTapDisableCmd,
            )
        }
    }
}

internal object CaptureTapReadback {
    fun isEnabled(output: String): Boolean = readState(output, "ENABLE_EXIT")?.let {
        it == "1" || it.equals("On", ignoreCase = true)
    } == true

    fun isDisabled(output: String): Boolean = readState(output, "DISABLE_EXIT")?.let {
        it == "0" || it.equals("Off", ignoreCase = true)
    } == true

    private fun readState(output: String, actionExitMarker: String): String? {
        if (output.lineSequence().none { it.trim() == "$actionExitMarker=0" }) return null
        if (output.lineSequence().none { it.trim() == "READBACK_EXIT=0" }) return null
        val stateLines = output.lineSequence()
            .map(String::trim)
            .filter {
                it.isNotEmpty() &&
                    !it.startsWith("$actionExitMarker=") &&
                    !it.startsWith("READBACK_EXIT=")
            }
            .toList()
        val stateLine = stateLines.firstOrNull { it.contains("VOC_REC_DL") }
            ?: stateLines.lastOrNull()
            ?: return null
        val values = stateLine.substringAfter(':', stateLine).trim().split(Regex("\\s+"))
        return values.firstOrNull()
    }
}
