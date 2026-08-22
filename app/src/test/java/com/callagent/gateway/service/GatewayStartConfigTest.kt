package com.callagent.gateway.service

import org.junit.Assert.assertEquals
import org.junit.Test

class GatewayStartConfigTest {
    @Test
    fun missingPortExtraPreservesPersistedPort() {
        // Given: a restart intent without an explicit port and a saved phone-facing port.
        val persistedPort = 5062

        // When: the service start port is resolved.
        val port = GatewayStartConfig.resolvePort(false, 5060, persistedPort)

        // Then: the persisted port remains authoritative.
        assertEquals(5062, port)
    }

    @Test
    fun explicitPortExtraOverridesPersistedPort() {
        // Given: a configuration intent with an explicit replacement port.
        val persistedPort = 5060

        // When: the service start port is resolved.
        val port = GatewayStartConfig.resolvePort(true, 5062, persistedPort)

        // Then: the explicit value is selected.
        assertEquals(5062, port)
    }
}
