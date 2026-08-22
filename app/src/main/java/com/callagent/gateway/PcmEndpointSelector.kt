package com.callagent.gateway

internal data class PcmEndpoint(
    val card: Int,
    val device: Int,
)

internal object PcmEndpointSelector {
    private val pcmLine = Regex("^\\s*(\\d+)-(\\d+):\\s*(.+?)\\s*:\\s*(.*)$")
    private val captureCapability = Regex("\\bcapture\\s+\\d+\\b")

    fun findCaptureEndpoint(inventory: String, pcmName: String): PcmEndpoint? =
        inventory.lineSequence().mapNotNull { line ->
            val match = pcmLine.matchEntire(line) ?: return@mapNotNull null
            val name = match.groupValues[3].removeSuffix("(*)").trim()
            val capabilities = match.groupValues[4]
            if (!name.equals(pcmName, ignoreCase = true) || !captureCapability.containsMatchIn(capabilities)) {
                return@mapNotNull null
            }
            PcmEndpoint(
                card = match.groupValues[1].toInt(),
                device = match.groupValues[2].toInt(),
            )
        }.firstOrNull()
}
