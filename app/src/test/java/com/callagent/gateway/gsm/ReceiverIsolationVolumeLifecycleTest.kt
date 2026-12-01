package com.callagent.gateway.gsm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceiverIsolationVolumeLifecycleTest {
    @Test
    fun requestedIsolationSnapshotsThenSetsVoiceToOneAndRestoresOriginalValue() {
        val events = mutableListOf<String>()
        val lifecycle = lifecycle(events, initialVoiceVolume = 5)

        assertTrue(lifecycle.enable(enabled = true).changed)
        assertTrue(lifecycle.restore().restored)

        assertEquals(listOf("voice-snapshot", "voice-set:1", "voice-set:5"), events)
    }

    @Test
    fun restoreUsesArbitraryPriorVoiceValueExactlyOnce() {
        val events = mutableListOf<String>()
        val lifecycle = lifecycle(events, initialVoiceVolume = 11)

        lifecycle.enable(enabled = true)
        assertTrue(lifecycle.restore().restored)
        assertFalse(lifecycle.restore().restored)

        assertEquals(listOf("voice-snapshot", "voice-set:1", "voice-set:11"), events)
    }

    @Test
    fun disabledIsolationLeavesVoiceAndMusicUntouched() {
        val events = mutableListOf<String>()
        val lifecycle = lifecycle(events, initialVoiceVolume = 5)

        assertFalse(lifecycle.enable(enabled = false).changed)
        assertFalse(lifecycle.restore().restored)

        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun failedSetDoesNotRetainSnapshotOrChangeAcceptedMediaBehavior() {
        val events = mutableListOf<String>()
        val lifecycle = ReceiverIsolationVolumeLifecycle(
            object : ReceiverIsolationVolumeLifecycle.Operations {
                override fun getVoiceVolume(): Int {
                    events += "voice-snapshot"
                    return 5
                }

                override fun setVoiceVolume(volume: Int) {
                    events += "voice-set:$volume"
                    throw SecurityException("denied")
                }
            },
        )

        val result = lifecycle.enable(enabled = true)

        assertFalse(result.changed)
        assertTrue(result.failure is SecurityException)
        assertFalse(lifecycle.restore().restored)
        assertEquals(listOf("voice-snapshot", "voice-set:1"), events)
    }

    private fun lifecycle(
        events: MutableList<String>,
        initialVoiceVolume: Int,
    ) = ReceiverIsolationVolumeLifecycle(
        object : ReceiverIsolationVolumeLifecycle.Operations {
            override fun getVoiceVolume(): Int {
                events += "voice-snapshot"
                return initialVoiceVolume
            }

            override fun setVoiceVolume(volume: Int) {
                events += "voice-set:$volume"
            }
        },
    )
}
