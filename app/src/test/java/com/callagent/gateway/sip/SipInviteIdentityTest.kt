package com.callagent.gateway.sip

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SipInviteIdentityTest {
    @Test
    fun callerMetadataDoesNotReplaceAuthenticatedFromUser() {
        // Given: an authenticated gateway user and cellular caller metadata.
        val cellularCaller = "+15551234567"

        // When: an outbound INVITE is built.
        val invite = SipBuilder.invite(
            targetUri = "sip:gsmgw@example.test",
            username = "gsmgw",
            domain = "example.test",
            localIp = "192.0.2.10",
            localPort = 5060,
            callId = "call@example.test",
            cseq = 1,
            localRtpPort = 30000,
            fromTag = "tag1",
            callerIdNumber = cellularCaller,
            callerIdName = "GSM caller",
        )

        // Then: Asterisk can identify the endpoint by the authenticated username.
        assertTrue(invite.contains("From: \"GSM caller\" <sip:gsmgw@example.test>;tag=tag1"))
        assertFalse(invite.contains("sip:$cellularCaller@example.test"))
    }
}
