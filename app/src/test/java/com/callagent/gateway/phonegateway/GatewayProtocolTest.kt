package com.callagent.gateway.phonegateway

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayProtocolTest {
    private val specHello = """
        {"type":"hello","protocol":1,"features":[],
         "client":{"name":"my-gateway","version":"1.0.0","platform":"android"},
         "lines":[{"line_id":"sim1","number":"+15551234567"}],
         "audio":{"formats":["pcm16","ulaw"],"sample_rates":[8000]},
         "active_calls":[{"call_id":"c-120","run_id":"450"}]}
    """.trimIndent()

    private fun hello() = Hello(
        client = ClientInfo("my-gateway", "1.0.0"),
        lines = listOf(HelloLine("sim1", "+15551234567")),
        activeCalls = listOf(ActiveCall("c-120", "450")),
    )

    @Test
    fun helloMatchesSpecExample() {
        // Given: a hello built from the spec example values.
        // When: it is encoded.
        val encoded = GatewayProtocol.encode(hello())

        // Then: it is structurally identical to the spec JSON.
        assertTrue(JSONObject(specHello).similar(JSONObject(encoded)))
    }

    @Test
    fun specHelloDecodesToSameMessage() {
        val parsed = GatewayProtocol.decodeClient(specHello)
        assertEquals(ParseResult.Ok(hello()), parsed)
    }

    @Test
    fun helloOmitsAbsentOptionalFields() {
        val o = JSONObject(GatewayProtocol.encode(Hello(ClientInfo("n", "1"), listOf(HelloLine("sim1")))))
        assertFalse(o.getJSONArray("lines").getJSONObject(0).has("number"))
        assertEquals(0, o.getJSONArray("active_calls").length())
    }

    @Test
    fun clientMessagesRoundTrip() {
        val messages: List<ClientMessage> = listOf(
            hello(),
            IncomingCall("c-123", "sim1", "+1555", "+1666"),
            IncomingCall("c-123", "sim1", "+1555", null),
            DialAck("456", "c-124"),
            DialReject("456", "busy"),
            CallState("c-124", GatewayCallState.RINGING, "456", null),
            CallState("c-124", GatewayCallState.FAILED, null, "timeout"),
            CallState("c-124", GatewayCallState.ENDED),
            Ping,
            Pong,
        )
        messages.forEach { m ->
            assertEquals(m, (GatewayProtocol.decodeClient(GatewayProtocol.encode(m)) as ParseResult.Ok<*>).message)
        }
    }

    @Test
    fun callStateWithoutRunIdHasNoRunIdKey() {
        val o = JSONObject(GatewayProtocol.encode(CallState("c-1", GatewayCallState.FAILED, null, "timeout")))
        assertFalse(o.has("run_id"))
        assertEquals("failed", o.getString("state"))
        assertEquals("timeout", o.getString("reason"))
    }

    @Test
    fun serverMessagesRoundTrip() {
        val messages: List<ServerMessage> = listOf(
            Welcome(
                1, emptyList(), "cfg", "dev", "2026-01-01T00:00:00Z",
                listOf(WelcomeLine("sim1", true), WelcomeLine("sim2", false, "unknown_line")),
            ),
            Dial("456", "sim1", "+1555"),
            MediaUrl("456", "c-123", "wss://h/api/v1/telephony/ws/1/2/3/tok", MediaAudio("pcm16", 8000, 20)),
            RejectIncoming("c-123", "busy"),
            Hangup("456", "c-123"),
            Hangup(null, "c-9"),
            ServerError("protocol_unsupported", "nope"),
            Ping,
            Pong,
        )
        messages.forEach { m ->
            assertEquals(m, (GatewayProtocol.decodeServer(GatewayProtocol.encode(m)) as ParseResult.Ok<*>).message)
        }
    }

    @Test
    fun unknownTypeIsAResultNotAnException() {
        assertEquals(ParseResult.UnknownType("future_thing"), GatewayProtocol.decodeServer("""{"type":"future_thing","x":1}"""))
    }

    @Test
    fun malformedInputIsAResult() {
        assertTrue(GatewayProtocol.decodeServer("not json") is ParseResult.Malformed)
        assertTrue(GatewayProtocol.decodeServer("""{"no_type":1}""") is ParseResult.Malformed)
        assertTrue(GatewayProtocol.decodeServer("""{"type":"dial","run_id":"1"}""") is ParseResult.Malformed)
    }

    @Test
    fun numericRunIdIsAccepted() {
        val parsed = GatewayProtocol.decodeServer("""{"type":"dial","run_id":456,"line_id":"sim1","number":"+1"}""")
        assertEquals(ParseResult.Ok(Dial("456", "sim1", "+1")), parsed)
    }

    @Test
    fun mediaUrlToStringRedactsUrl() {
        val m = MediaUrl("1", "c", "wss://secret-host/token123", MediaAudio("ulaw", 8000, 20))
        assertFalse(m.toString().contains("token123"))
        assertFalse(m.toString().contains("secret-host"))
    }
}
