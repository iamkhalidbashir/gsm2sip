package com.callagent.gateway.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayPrefsTest {
    @Test
    fun sipSettingsNeedServerAndUser() {
        assertTrue(GatewayPrefs.hasSipSettings("sip.example.com", "100"))
    }

    @Test
    fun missingOrEmptyServerOrUserIsNotSipSettings() {
        assertFalse(GatewayPrefs.hasSipSettings(null, "100"))
        assertFalse(GatewayPrefs.hasSipSettings("sip.example.com", ""))
        assertFalse(GatewayPrefs.hasSipSettings("", ""))
    }
}
