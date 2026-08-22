package com.callagent.gateway.gsm

import org.junit.Assert.assertEquals
import org.junit.Test

class MixerSnapshotCodecTest {
    @Test
    fun restoresBooleanAndIntegerValuesInDeclaredControlOrder() {
        val controls = listOf(
            "MultiMedia9 Mixer VOC_REC_DL",
            "Voice Tx Mute",
        )
        val output = """
            Voice Tx Mute: -1 -1 -1 (dsrange 0->-1)
            MultiMedia9 Mixer VOC_REC_DL: Off On
        """.trimIndent()

        val snapshot = MixerSnapshotCodec.parse(output, controls)

        assertEquals(
            "/system/bin/tinymix 'MultiMedia9 Mixer VOC_REC_DL' 0 1; " +
                "/system/bin/tinymix 'Voice Tx Mute' -1 -1 -1",
            MixerSnapshotCodec.restoreCommand("/system/bin/tinymix", snapshot),
        )
    }

    @Test
    fun serializesSnapshotForCrashSafePersistence() {
        val snapshot = listOf(
            MixerControlState("MultiMedia9 Mixer VOC_REC_DL", listOf("0", "1")),
            MixerControlState("Voice Tx Mute", listOf("-1", "-1", "-1")),
        )

        assertEquals(snapshot, MixerSnapshotCodec.deserialize(MixerSnapshotCodec.serialize(snapshot)))
    }
}
