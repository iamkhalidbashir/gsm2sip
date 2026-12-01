package com.callagent.gateway.bridge

import org.junit.Assert.assertEquals
import org.junit.Test

class TransportModeSelectorTest {
    @Test
    fun freshInstallSelectsGateway() {
        // Given: no saved mode and no saved SIP settings.
        // When: the transport mode is selected.
        val mode = TransportModeSelector.select(savedMode = null, hasSavedSipSettings = false)

        // Then: a fresh install uses the SayHi Gateway.
        assertEquals(TransportMode.GATEWAY, mode)
    }

    @Test
    fun upgradeWithSavedSipSettingsKeepsSip() {
        // Given: a 2.9.x upgrade with SIP settings but no transport preference yet.
        val mode = TransportModeSelector.select(savedMode = null, hasSavedSipSettings = true)

        // Then: SIP stays selected so the device keeps working.
        assertEquals(TransportMode.SIP, mode)
    }

    @Test
    fun explicitGatewayChoiceWinsOverSavedSipSettings() {
        val mode = TransportModeSelector.select(savedMode = "gateway", hasSavedSipSettings = true)

        assertEquals(TransportMode.GATEWAY, mode)
    }

    @Test
    fun explicitSipChoiceWinsWithoutSavedSipSettings() {
        val mode = TransportModeSelector.select(savedMode = "sip", hasSavedSipSettings = false)

        assertEquals(TransportMode.SIP, mode)
    }

    @Test
    fun unrecognisedSavedValueFallsBackToTheDefaultRule() {
        assertEquals(
            TransportMode.GATEWAY,
            TransportModeSelector.select(savedMode = "bogus", hasSavedSipSettings = false),
        )
        assertEquals(
            TransportMode.SIP,
            TransportModeSelector.select(savedMode = "", hasSavedSipSettings = true),
        )
    }

    @Test
    fun oldStyleStartIntentWithSipExtrasSelectsSip() {
        // Given: a pre-2.10 start intent (server + user extras, no transport), nothing saved.
        val mode = TransportModeSelector.selectForStart(
            intentMode = null, savedMode = null,
            intentServer = "sip.example.com", intentUser = "100",
            hasSavedSipSettings = false,
        )

        assertEquals(TransportMode.SIP, mode)
    }

    @Test
    fun startIntentWithoutSipExtrasOnFreshInstallSelectsGateway() {
        val mode = TransportModeSelector.selectForStart(
            intentMode = null, savedMode = null,
            intentServer = "sip.example.com", intentUser = "",
            hasSavedSipSettings = false,
        )

        assertEquals(TransportMode.GATEWAY, mode)
    }

    @Test
    fun explicitIntentModeBeatsSavedModeAndSipExtras() {
        val mode = TransportModeSelector.selectForStart(
            intentMode = "gateway", savedMode = "sip",
            intentServer = "sip.example.com", intentUser = "100",
            hasSavedSipSettings = true,
        )

        assertEquals(TransportMode.GATEWAY, mode)
    }

    @Test
    fun savedModeIsUsedWhenIntentHasNoMode() {
        val mode = TransportModeSelector.selectForStart(
            intentMode = null, savedMode = "gateway",
            intentServer = null, intentUser = null,
            hasSavedSipSettings = true,
        )

        assertEquals(TransportMode.GATEWAY, mode)
    }
}
