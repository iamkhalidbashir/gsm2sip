package com.callagent.gateway.bridge

enum class TransportMode(val prefValue: String) {
    GATEWAY("gateway"),
    SIP("sip"),
}

object TransportModeSelector {
    /**
     * An explicit saved choice wins.  Without one, saved SIP settings mean an upgrade from
     * 2.9.x (keep SIP); otherwise it is a fresh install (GATEWAY).  An unrecognised saved
     * value is treated as unset.
     */
    fun select(savedMode: String?, hasSavedSipSettings: Boolean): TransportMode {
        val explicit = TransportMode.values().firstOrNull {
            it.prefValue.equals(savedMode?.trim(), ignoreCase = true)
        }
        return explicit ?: if (hasSavedSipSettings) TransportMode.SIP else TransportMode.GATEWAY
    }

    /**
     * Mode for a service start intent.  An explicit intent mode wins, then the saved mode.
     * An old-style intent (SIP server + user extras, no transport extra) counts as SIP settings.
     */
    fun selectForStart(
        intentMode: String?,
        savedMode: String?,
        intentServer: String?,
        intentUser: String?,
        hasSavedSipSettings: Boolean,
    ): TransportMode = select(
        intentMode ?: savedMode,
        hasSavedSipSettings || (!intentServer.isNullOrEmpty() && !intentUser.isNullOrEmpty()),
    )
}
