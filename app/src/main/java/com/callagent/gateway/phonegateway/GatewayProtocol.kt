package com.callagent.gateway.phonegateway

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Phone Gateway protocol 1: message types and JSON encode/decode. No Android-only APIs.
 * Spec: docs/phone-gateway/plan-v4.2.md ("Phone Gateway protocol 1" and "v4.1 additions").
 */
sealed interface GatewayMessage

sealed interface ClientMessage : GatewayMessage

sealed interface ServerMessage : GatewayMessage

/** Sent by both sides; answered with [Pong] by the peer. */
object Ping : ClientMessage, ServerMessage {
    override fun toString() = "Ping"
}

object Pong : ClientMessage, ServerMessage {
    override fun toString() = "Pong"
}

data class HelloLine(val lineId: String, val number: String? = null)

data class ClientInfo(val name: String, val version: String, val platform: String = "android")

data class AudioCaps(
    val formats: List<String> = listOf("pcm16", "ulaw"),
    val sampleRates: List<Int> = listOf(8000),
)

data class ActiveCall(val callId: String, val runId: String? = null)

/** Call states the client reports in `call_state`. */
enum class GatewayCallState(val wire: String) {
    RINGING("ringing"),
    ANSWERED("answered"),
    BUSY("busy"),
    NO_ANSWER("no_answer"),
    FAILED("failed"),
    ENDED("ended");

    val isTerminal: Boolean get() = this == BUSY || this == NO_ANSWER || this == FAILED || this == ENDED

    companion object {
        fun fromWire(wire: String): GatewayCallState? = values().firstOrNull { it.wire == wire }
    }
}

data class Hello(
    val client: ClientInfo,
    val lines: List<HelloLine>,
    val activeCalls: List<ActiveCall> = emptyList(),
    val protocol: Int = GatewayProtocol.VERSION,
    val features: List<String> = emptyList(),
    val audio: AudioCaps = AudioCaps(),
) : ClientMessage

data class IncomingCall(
    val callId: String,
    val lineId: String,
    val from: String,
    val to: String? = null,
) : ClientMessage

data class DialAck(val runId: String, val callId: String) : ClientMessage

data class DialReject(val runId: String, val reason: String) : ClientMessage

/** [runId] is optional (unknown for inbound calls until `media_url`). */
data class CallState(
    val callId: String,
    val state: GatewayCallState,
    val runId: String? = null,
    val reason: String? = null,
) : ClientMessage

data class WelcomeLine(val lineId: String, val accepted: Boolean, val reason: String? = null)

data class Welcome(
    val protocol: Int,
    val features: List<String>,
    val configId: String?,
    val deviceId: String?,
    val serverTime: String?,
    val lines: List<WelcomeLine>,
) : ServerMessage

data class Dial(val runId: String, val lineId: String, val number: String) : ServerMessage

data class MediaAudio(val format: String, val sampleRate: Int, val frameMs: Int)

/** [url] is opaque and carries a media token: it is redacted from [toString] and must never be logged. */
data class MediaUrl(
    val runId: String,
    val callId: String,
    val url: String,
    val audio: MediaAudio,
) : ServerMessage {
    override fun toString() = "MediaUrl(runId=$runId, callId=$callId, url=<redacted>, audio=$audio)"
}

data class RejectIncoming(val callId: String, val reason: String?) : ServerMessage

/** At least one of the ids is normally present. */
data class Hangup(val runId: String?, val callId: String?) : ServerMessage

data class ServerError(val code: String, val message: String?) : ServerMessage

/** Result of decoding: unknown types and bad input are values, never exceptions. */
sealed interface ParseResult<out T> {
    data class Ok<T>(val message: T) : ParseResult<T>
    data class UnknownType(val type: String) : ParseResult<Nothing>
    data class Malformed(val reason: String) : ParseResult<Nothing>
}

object GatewayProtocol {
    const val VERSION = 1

    const val ERROR_PROTOCOL_UNSUPPORTED = "protocol_unsupported"

    // ---- client -> server -------------------------------------------------

    fun encode(m: ClientMessage): String = clientJson(m).toString()

    private fun clientJson(m: ClientMessage): JSONObject = when (m) {
        is Ping -> JSONObject().put("type", "ping")
        is Pong -> JSONObject().put("type", "pong")
        is Hello -> JSONObject().apply {
            put("type", "hello")
            put("protocol", m.protocol)
            put("features", JSONArray(m.features))
            put(
                "client",
                JSONObject()
                    .put("name", m.client.name)
                    .put("version", m.client.version)
                    .put("platform", m.client.platform),
            )
            put(
                "lines",
                JSONArray().also { arr ->
                    m.lines.forEach { l ->
                        arr.put(JSONObject().put("line_id", l.lineId).putOpt("number", l.number))
                    }
                },
            )
            put(
                "audio",
                JSONObject()
                    .put("formats", JSONArray(m.audio.formats))
                    .put("sample_rates", JSONArray(m.audio.sampleRates)),
            )
            put(
                "active_calls",
                JSONArray().also { arr ->
                    m.activeCalls.forEach { c ->
                        arr.put(JSONObject().put("call_id", c.callId).putOpt("run_id", c.runId))
                    }
                },
            )
        }
        is IncomingCall -> JSONObject()
            .put("type", "incoming_call")
            .put("call_id", m.callId)
            .put("line_id", m.lineId)
            .put("from", m.from)
            .putOpt("to", m.to)
        is DialAck -> JSONObject().put("type", "dial_ack").put("run_id", m.runId).put("call_id", m.callId)
        is DialReject -> JSONObject().put("type", "dial_reject").put("run_id", m.runId).put("reason", m.reason)
        is CallState -> JSONObject()
            .put("type", "call_state")
            .put("call_id", m.callId)
            .putOpt("run_id", m.runId)
            .put("state", m.state.wire)
            .putOpt("reason", m.reason)
    }

    /** Decode a client message (used by fake servers in tests and reference tooling). */
    fun decodeClient(text: String): ParseResult<ClientMessage> = decode(text) { type, o ->
        when (type) {
            "ping" -> Ping
            "pong" -> Pong
            "hello" -> Hello(
                protocol = o.int("protocol"),
                features = o.strings("features"),
                client = o.obj("client").let {
                    ClientInfo(it.req("name"), it.req("version"), it.str("platform") ?: "android")
                },
                lines = o.objs("lines").map { HelloLine(it.req("line_id"), it.str("number")) },
                audio = o.obj("audio").let { a ->
                    AudioCaps(a.strings("formats"), a.ints("sample_rates"))
                },
                activeCalls = o.objs("active_calls").map { ActiveCall(it.req("call_id"), it.str("run_id")) },
            )
            "incoming_call" -> IncomingCall(o.req("call_id"), o.req("line_id"), o.req("from"), o.str("to"))
            "dial_ack" -> DialAck(o.req("run_id"), o.req("call_id"))
            "dial_reject" -> DialReject(o.req("run_id"), o.req("reason"))
            "call_state" -> {
                val wire = o.req("state")
                CallState(
                    callId = o.req("call_id"),
                    state = GatewayCallState.fromWire(wire) ?: throw Bad("unknown state"),
                    runId = o.str("run_id"),
                    reason = o.str("reason"),
                )
            }
            else -> null
        }
    }

    // ---- server -> client -------------------------------------------------

    fun decodeServer(text: String): ParseResult<ServerMessage> = decode(text) { type, o ->
        when (type) {
            "ping" -> Ping
            "pong" -> Pong
            "welcome" -> Welcome(
                protocol = o.int("protocol"),
                features = o.strings("features"),
                configId = o.str("config_id"),
                deviceId = o.str("device_id"),
                serverTime = o.str("server_time"),
                lines = o.objs("lines").map {
                    WelcomeLine(it.req("line_id"), it.optBoolean("accepted", false), it.str("reason"))
                },
            )
            "dial" -> Dial(o.req("run_id"), o.req("line_id"), o.req("number"))
            "media_url" -> MediaUrl(
                runId = o.req("run_id"),
                callId = o.req("call_id"),
                url = o.req("url"),
                audio = o.obj("audio").let {
                    MediaAudio(it.req("format"), it.int("sample_rate"), it.optInt("frame_ms", 20))
                },
            )
            "reject_incoming" -> RejectIncoming(o.req("call_id"), o.str("reason"))
            "hangup" -> Hangup(o.str("run_id"), o.str("call_id"))
            "error" -> ServerError(o.req("code"), o.str("message"))
            else -> null
        }
    }

    fun encode(m: ServerMessage): String = serverJson(m).toString()

    private fun serverJson(m: ServerMessage): JSONObject = when (m) {
        is Ping -> JSONObject().put("type", "ping")
        is Pong -> JSONObject().put("type", "pong")
        is Welcome -> JSONObject().apply {
            put("type", "welcome")
            put("protocol", m.protocol)
            put("features", JSONArray(m.features))
            putOpt("config_id", m.configId)
            putOpt("device_id", m.deviceId)
            putOpt("server_time", m.serverTime)
            put(
                "lines",
                JSONArray().also { arr ->
                    m.lines.forEach { l ->
                        arr.put(
                            JSONObject().put("line_id", l.lineId).put("accepted", l.accepted).putOpt("reason", l.reason),
                        )
                    }
                },
            )
        }
        is Dial -> JSONObject().put("type", "dial").put("run_id", m.runId).put("line_id", m.lineId).put("number", m.number)
        is MediaUrl -> JSONObject()
            .put("type", "media_url")
            .put("run_id", m.runId)
            .put("call_id", m.callId)
            .put("url", m.url)
            .put(
                "audio",
                JSONObject()
                    .put("format", m.audio.format)
                    .put("sample_rate", m.audio.sampleRate)
                    .put("frame_ms", m.audio.frameMs),
            )
        is RejectIncoming -> JSONObject().put("type", "reject_incoming").put("call_id", m.callId).putOpt("reason", m.reason)
        is Hangup -> JSONObject().put("type", "hangup").putOpt("run_id", m.runId).putOpt("call_id", m.callId)
        is ServerError -> JSONObject().put("type", "error").put("code", m.code).putOpt("message", m.message)
    }

    // ---- helpers ----------------------------------------------------------

    private class Bad(message: String) : Exception(message)

    private inline fun <T : GatewayMessage> decode(
        text: String,
        build: (type: String, o: JSONObject) -> T?,
    ): ParseResult<T> {
        val o = try {
            JSONObject(text)
        } catch (e: JSONException) {
            return ParseResult.Malformed("not a JSON object")
        }
        val type = o.opt("type") as? String ?: return ParseResult.Malformed("missing type")
        return try {
            val msg = build(type, o) ?: return ParseResult.UnknownType(type)
            ParseResult.Ok(msg)
        } catch (e: Bad) {
            ParseResult.Malformed("$type: ${e.message}")
        } catch (e: JSONException) {
            ParseResult.Malformed("$type: ${e.message}")
        }
    }

    /** String value; numbers are accepted (run ids may arrive as numbers). Null if absent or JSON null. */
    private fun JSONObject.str(key: String): String? = if (isNull(key)) null else get(key).toString()

    private fun JSONObject.req(key: String): String = str(key) ?: throw Bad("missing $key")

    private fun JSONObject.int(key: String): Int =
        if (isNull(key)) throw Bad("missing $key") else getInt(key)

    private fun JSONObject.obj(key: String): JSONObject = optJSONObject(key) ?: throw Bad("missing $key")

    private fun JSONObject.objs(key: String): List<JSONObject> {
        val arr = optJSONArray(key) ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
    }

    private fun JSONObject.strings(key: String): List<String> {
        val arr = optJSONArray(key) ?: return emptyList()
        return (0 until arr.length()).map { arr.get(it).toString() }
    }

    private fun JSONObject.ints(key: String): List<Int> {
        val arr = optJSONArray(key) ?: return emptyList()
        return (0 until arr.length()).map { arr.getInt(it) }
    }
}
