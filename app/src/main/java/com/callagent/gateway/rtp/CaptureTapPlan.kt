package com.callagent.gateway.rtp

import com.callagent.gateway.DeviceProfile
import com.callagent.gateway.gsm.CallAudioSetupActions

internal data class CaptureTapPlan(
    val settleDelayMs: Long,
    val waitForSafetyRetoggle: Boolean,
    val controls: List<String>,
    val enableCmd: String,
    val readbackCmd: String,
    val disableCmds: List<String>,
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
                settleDelayMs = if (actions.runDelayedPhysicalMicIsolation) 0L else ROUTE_SETTLE_DELAY_MS,
                waitForSafetyRetoggle = !actions.runDelayedPhysicalMicIsolation,
                controls = listOf("MultiMedia9 Mixer VOC_REC_DL"),
                enableCmd = profile.captureTapEnableCmd,
                readbackCmd = profile.captureTapReadbackCmd,
                disableCmds = listOf(profile.captureTapDisableCmd),
            )
        }
    }
}

internal object CaptureTapReadback {
    fun isEnabled(output: String, plan: CaptureTapPlan): Boolean =
        hasSuccessfulMarkers(output, "ENABLE_EXIT") &&
            plan.controls.all { readControlState(output, it) in enabledValues }

    fun isControlDisabled(output: String, plan: CaptureTapPlan, control: String): Boolean =
        control in plan.controls &&
            hasSuccessfulMarkers(output, "DISABLE_EXIT") &&
            readControlState(output, control) in disabledValues

    private val enabledValues = setOf("1", "On")
    private val disabledValues = setOf("0", "Off")

    private fun hasSuccessfulMarkers(output: String, actionExitMarker: String): Boolean {
        if (output.lineSequence().none { it.trim() == "$actionExitMarker=0" }) return false
        return output.lineSequence().any { it.trim() == "READBACK_EXIT=0" }
    }

    private fun readControlState(output: String, control: String): String? {
        val line = output.lineSequence().firstOrNull {
            it.substringBefore(':').trim() == control
        } ?: return null
        return line.substringAfter(':', "").trim().split(Regex("\\s+")).firstOrNull()
    }
}
