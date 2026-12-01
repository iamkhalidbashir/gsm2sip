package com.callagent.gateway.service

import android.content.SharedPreferences
import android.net.Uri
import com.callagent.gateway.bridge.DEFAULT_LINE_ID
import com.callagent.gateway.bridge.TransportMode
import com.callagent.gateway.bridge.TransportModeSelector

/** Everything needed to start the gateway, read from the "gateway" SharedPreferences. */
data class GatewaySettings(
    val mode: TransportMode,
    val server: String,
    val port: Int,
    val user: String,
    val pass: String,
    val gatewayUrl: String,
    val gatewayToken: String,
    val lineId: String = DEFAULT_LINE_ID,
    val lineNumber: String? = null,
) {
    val isComplete: Boolean
        get() = when (mode) {
            TransportMode.SIP -> GatewayPrefs.hasSipSettings(server, user)
            TransportMode.GATEWAY -> gatewayUrl.isNotEmpty() && gatewayToken.isNotEmpty()
        }

    /** Log-safe description (never includes the token or the full URL). */
    fun describe(): String = when (mode) {
        TransportMode.SIP -> "$user@$server:$port"
        TransportMode.GATEWAY -> "gateway ${Uri.parse(gatewayUrl).host ?: "?"}"
    }
}

object GatewayPrefs {
    const val NAME = "gateway"
    const val KEY_TRANSPORT = "transport"
    const val KEY_GATEWAY_URL = "gateway_url"
    const val KEY_GATEWAY_TOKEN = "gateway_token"
    const val KEY_GATEWAY_LINE_ID = "gateway_line_id"
    const val KEY_GATEWAY_LINE_NUMBER = "gateway_line_number"

    fun hasSipSettings(server: String?, user: String?): Boolean =
        !server.isNullOrEmpty() && !user.isNullOrEmpty()

    fun hasSavedSipSettings(prefs: SharedPreferences): Boolean =
        hasSipSettings(prefs.getString("server", ""), prefs.getString("user", ""))

    fun transportMode(prefs: SharedPreferences): TransportMode =
        TransportModeSelector.select(prefs.getString(KEY_TRANSPORT, null), hasSavedSipSettings(prefs))

    fun load(prefs: SharedPreferences): GatewaySettings = GatewaySettings(
        mode = transportMode(prefs),
        server = prefs.getString("server", "") ?: "",
        port = prefs.getInt("port", 5060),
        user = prefs.getString("user", "") ?: "",
        pass = prefs.getString("pass", "") ?: "",
        gatewayUrl = prefs.getString(KEY_GATEWAY_URL, "") ?: "",
        gatewayToken = prefs.getString(KEY_GATEWAY_TOKEN, "") ?: "",
        lineId = prefs.getString(KEY_GATEWAY_LINE_ID, null)?.trim().takeUnless { it.isNullOrEmpty() }
            ?: DEFAULT_LINE_ID,
        lineNumber = prefs.getString(KEY_GATEWAY_LINE_NUMBER, null)?.trim().takeUnless { it.isNullOrEmpty() },
    )
}
