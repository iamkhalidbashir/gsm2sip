package com.callagent.gateway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PcmEndpointSelectorTest {
    @Test
    fun findsNamedCaptureEndpointWithoutAssumingCardOrDevice() {
        val inventory = """
            00-04: MultiMedia3 (*) :  : playback 1
            03-07: MultiMedia9 (*) :  : playback 1 : capture 1
        """.trimIndent()

        assertEquals(
            PcmEndpoint(card = 3, device = 7),
            PcmEndpointSelector.findCaptureEndpoint(inventory, "MultiMedia9"),
        )
    }

    @Test
    fun rejectsPlaybackOnlyEndpoint() {
        val inventory = "03-07: MultiMedia9 (*) :  : playback 1"

        assertNull(PcmEndpointSelector.findCaptureEndpoint(inventory, "MultiMedia9"))
    }
}
