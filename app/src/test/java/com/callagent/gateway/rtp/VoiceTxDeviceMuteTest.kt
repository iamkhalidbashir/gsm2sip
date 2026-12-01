package com.callagent.gateway.rtp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceTxDeviceMuteTest {
    @Test
    fun fixedOperationContractAcceptsOnlyPreflightMuteAndRestore() {
        assertEquals(listOf("preflight", "mute", "restore"), VoiceTxDeviceMuteOperation.entries.map { it.argument })
        assertFalse(VoiceTxDeviceMuteOperation.entries.any { it.argument.contains(" ") })
    }

    @Test
    fun helperResultRequiresExactOkWithoutExtraOutput() {
        assertTrue(VoiceTxDeviceMuteResult.isSuccess("OK"))
        assertFalse(VoiceTxDeviceMuteResult.isSuccess("OK\nwarning"))
        assertFalse(VoiceTxDeviceMuteResult.isSuccess(""))
    }
}
