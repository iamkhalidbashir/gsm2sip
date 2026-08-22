package com.callagent.gateway.sip

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SipAuthTest {
    @Test
    fun qopAuthUsesRfcDigestFields() {
        // Given: the RFC 2617 qop=auth example values.
        val params = SipAuth.AuthParams(
            realm = "testrealm@host.com",
            nonce = "dcd98b7102dd2f0e8b11d0f600bfb0c093",
            opaque = "5ccc069c403ebaf9f0171e9517f40e41",
            qop = "auth",
        )

        // When: the authorization header is built with a deterministic nonce count.
        val header = SipAuth.buildAuthHeader(
            method = "GET",
            uri = "/dir/index.html",
            username = "Mufasa",
            password = "Circle Of Life",
            params = params,
            nonceCount = 1,
            cnonce = "0a4f113b",
        )

        // Then: the RFC response and all required qop fields are emitted.
        assertTrue(header.contains("response=\"6629fae49393a05397450978507c4ef1\""))
        assertTrue(header.contains("qop=auth"))
        assertTrue(header.contains("nc=00000001"))
        assertTrue(header.contains("cnonce=\"0a4f113b\""))
    }

    @Test
    fun legacyChallengeKeepsLegacyDigestShape() {
        // Given: a challenge without qop.
        val params = SipAuth.AuthParams("asterisk", "nonce", null, null)

        // When: the authorization header is built.
        val header = SipAuth.buildAuthHeader("INVITE", "sip:gsmgw@example.test", "gsmgw", "secret", params)

        // Then: qop-only fields are absent.
        assertFalse(header.contains("qop="))
        assertFalse(header.contains("nc="))
        assertFalse(header.contains("cnonce="))
    }
}
