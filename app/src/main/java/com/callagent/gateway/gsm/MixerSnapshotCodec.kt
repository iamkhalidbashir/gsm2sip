package com.callagent.gateway.gsm

import java.nio.charset.StandardCharsets
import java.util.Base64

internal data class MixerControlState(
    val name: String,
    val values: List<String>,
)

internal object MixerSnapshotCodec {
    private val integerValue = Regex("-?\\d+")

    fun parse(output: String, controls: List<String>): List<MixerControlState> {
        val declared = controls.toSet()
        val valuesByName = output.lineSequence().mapNotNull { line ->
            val name = line.substringBefore(':').trim()
            if (name !in declared) return@mapNotNull null
            val values = line.substringAfter(':', "")
                .substringBefore(" (")
                .trim()
                .split(' ')
                .filter(String::isNotEmpty)
                .map(::normalizeValue)
            if (values.isEmpty()) return@mapNotNull null
            name to values
        }.toMap()
        return controls.mapNotNull { name ->
            valuesByName[name]?.let { MixerControlState(name, it) }
        }
    }

    fun restoreCommand(bin: String, snapshot: List<MixerControlState>): String =
        snapshot.joinToString("; ") { state ->
            "$bin ${shellQuote(state.name)} ${state.values.joinToString(" ", transform = ::commandValue)}"
        }

    fun serialize(snapshot: List<MixerControlState>): String =
        snapshot.joinToString("\n") { state ->
            "${encode(state.name)}=${state.values.joinToString(",", transform = ::encode)}"
        }

    fun deserialize(serialized: String): List<MixerControlState> =
        serialized.lineSequence().mapNotNull { line ->
            if (line.isBlank()) return@mapNotNull null
            val separator = line.indexOf('=')
            if (separator <= 0) return@mapNotNull null
            val values = line.substring(separator + 1)
                .split(',')
                .filter(String::isNotEmpty)
                .map(::decode)
            if (values.isEmpty()) return@mapNotNull null
            MixerControlState(decode(line.substring(0, separator)), values)
        }.toList()

    private fun normalizeValue(value: String): String = when (value) {
        "On" -> "1"
        "Off" -> "0"
        else -> value
    }

    private fun commandValue(value: String): String =
        if (integerValue.matches(value)) value else shellQuote(value)

    private fun shellQuote(value: String): String =
        "'${value.replace("'", "'\"'\"'")}'"

    private fun encode(value: String): String =
        Base64.getUrlEncoder().withoutPadding()
            .encodeToString(value.toByteArray(StandardCharsets.UTF_8))

    private fun decode(value: String): String =
        String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8)
}
