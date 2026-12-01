package com.callagent.gateway.bridge

import java.net.DatagramSocket
import java.net.InetSocketAddress

/** Find a free UDP port in the 30000-40000 range (moved unchanged from CallOrchestrator). */
internal fun allocateRtpPort(): Int {
    for (port in 30000..40000 step 2) {
        try {
            DatagramSocket(null).use { sock ->
                sock.reuseAddress = true
                sock.bind(InetSocketAddress(port))
                return port
            }
        } catch (_: Exception) {
            continue
        }
    }
    throw RuntimeException("No free RTP port available")
}
