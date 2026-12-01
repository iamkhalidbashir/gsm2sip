package com.callagent.gateway.sip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit

class SipCallCancelTest {
    @Test
    fun cancelTerminatesUnansweredInboundInviteAndNotifiesBridge() {
        val client = SipClient("gateway", "secret", "example.test")
        SipClient::class.java.getDeclaredField("sendExecutor").apply {
            isAccessible = true
            set(client, DiscardingExecutor)
        }
        val call = SipCall("call-1", SipCall.Direction.INBOUND, client)
        call.originalInvite = parse("""
            INVITE sip:gateway@example.test SIP/2.0
            Via: SIP/2.0/UDP 192.0.2.1:5060;branch=z9hG4bK1
            From: <sip:caller@example.test>;tag=caller
            To: <sip:gateway@example.test>
            Call-ID: call-1
            CSeq: 1 INVITE
            Contact: <sip:caller@192.0.2.1:5060>
            Content-Length: 0

        """)
        var terminated = 0
        call.listener = object : SipCall.Listener {
            override fun onCallAnswered(call: SipCall) = Unit
            override fun onCallTerminated(call: SipCall) { terminated++ }
            override fun onRtpReady(
                call: SipCall,
                remoteRtpAddr: String,
                remoteRtpPort: Int,
                payloadType: Int,
            ) = Unit
        }

        val handled = call.handleMessage(parse("""
            CANCEL sip:gateway@example.test SIP/2.0
            Via: SIP/2.0/UDP 192.0.2.1:5060;branch=z9hG4bK1
            From: <sip:caller@example.test>;tag=caller
            To: <sip:gateway@example.test>
            Call-ID: call-1
            CSeq: 1 CANCEL
            Content-Length: 0

        """))

        assertTrue(handled)
        assertEquals(SipCall.State.TERMINATED, call.state)
        assertEquals(1, terminated)
    }

    private fun parse(message: String): SipMessage =
        requireNotNull(SipMessage.parse(message.trimIndent().trim().replace("\n", "\r\n") + "\r\n\r\n"))

    private object DiscardingExecutor : AbstractExecutorService() {
        override fun shutdown() = Unit
        override fun shutdownNow(): MutableList<Runnable> = mutableListOf()
        override fun isShutdown(): Boolean = false
        override fun isTerminated(): Boolean = false
        override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
        override fun execute(command: Runnable) = Unit
    }
}
