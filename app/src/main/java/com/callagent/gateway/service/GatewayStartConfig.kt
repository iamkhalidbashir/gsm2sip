package com.callagent.gateway.service

internal object GatewayStartConfig {
    fun resolvePort(hasExplicitPort: Boolean, explicitPort: Int, persistedPort: Int): Int =
        if (hasExplicitPort) explicitPort else persistedPort
}
