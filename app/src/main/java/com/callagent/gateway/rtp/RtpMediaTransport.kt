package com.callagent.gateway.rtp

import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * RTP/UDP implementation of [MediaTransport]: PCMA / PCMU / G.722 encode and
 * decode, RTP framing, symmetric-RTP latching, jitter buffer and silence
 * keepalive.  Code moved out of [RtpSession] unchanged.
 */
class RtpMediaTransport(
    private val localPort: Int,
    private val remoteAddr: String,
    private val remotePort: Int,
    private val payloadType: Int = RtpPacket.PT_PCMA,
) : MediaTransport {
    private var socket: DatagramSocket? = null

    // Owning session's running flag, supplied by beginMedia().
    @Volatile private var sessionActive: () -> Boolean = { false }

    // Codec
    private val g722Encoder = G722Codec()
    private val g722Decoder = G722Codec()

    // RTP state
    private var txSequence = 0
    private var txTimestamp = 0L
    private val txSsrc = (Math.random() * 0xFFFFFFFFL).toLong()

    // Symmetric RTP: latch onto the actual source address of received packets
    @Volatile private var latchedAddr: InetAddress? = null
    @Volatile private var latchedPort: Int = 0

    // Jitter buffer for received packets.  Capacity 8 (160ms) absorbs
    // network jitter without audible gaps.  The playback loop drains
    // excess above 5 (100ms) to bound latency — acceptable for a GSM
    // bridge that already has 100-200ms of inherent GSM latency.
    // Previous capacity=3 was too aggressive: any slight jitter caused
    // packet drops and choppy audio.
    private val jitterBuffer = ArrayBlockingQueue<ByteArray>(8)

    // RTP inactivity tracking
    @Volatile private var lastRtpReceivedTime = 0L

    // Packet counters and diagnostics
    @Volatile private var txPacketCount = 0L
    @Volatile private var rxPacketCount = 0L
    @Volatile private var firstRx = ""
    @Volatile private var firstTx = ""

    @Volatile override var captureLevels: (() -> Pair<Int, Int>)? = null

    @Volatile private var startErrorValue: String? = null

    // Resolved once in beginMedia(); null if resolution failed (send paths then skip).
    @Volatile private var remoteInet: InetAddress? = null

    override val captureSampleRate: Int = sampleRateFor(payloadType)
    override val playbackSampleRate: Int = sampleRateFor(payloadType)
    override val txFrameCount: Long get() = txPacketCount
    override val rxFrameCount: Long get() = rxPacketCount
    override val firstRxInfo: String get() = firstRx
    override val firstTxInfo: String get() = firstTx
    override val lastReceivedTimeMs: Long get() = lastRtpReceivedTime
    override val playbackQueueSize: Int get() = jitterBuffer.size
    override val startError: String? get() = startErrorValue

    override fun start(): Boolean {
        startErrorValue = null
        Log.i(TAG, "Starting RTP session: local=$localPort remote=$remoteAddr:$remotePort pt=$payloadType")

        try {
            socket = DatagramSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(localPort))
                soTimeout = 100
                receiveBufferSize = 262144
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to bind RTP socket on port $localPort: ${e.message}")
            startErrorValue = "Socket bind failed: ${e.message}"
            return false
        }
        return true
    }

    override fun beginMedia(isActive: () -> Boolean): Boolean {
        sessionActive = isActive

        // Send initial RTP keepalive to punch NAT pinhole before audio starts
        try {
            remoteInet = try {
                InetAddress.getByName(remoteAddr)
            } catch (e: Exception) {
                Log.e(TAG, "Direct capture remote address failed: ${e.message}")
                throw e
            }
            sendSilence(500, isActive)
            Log.i(TAG, "Sent NAT punch-through burst to $remoteAddr:$remotePort")
        } catch (e: Exception) {
            Log.w(TAG, "NAT punch-through failed: ${e.message}")
        }

        lastRtpReceivedTime = System.currentTimeMillis()
        Thread({ receiveLoop() }, "RTP-Recv-$localPort").start()
        return true
    }

    override fun stop() {
        socket?.close()
        socket = null
        jitterBuffer.clear()
    }

    /**
     * Send silence RTP packets for the specified duration (ms).
     *
     * Keeps the NAT pinhole alive and prevents Asterisk's RTP timeout
     * while AudioRecord is unavailable on cold boot.  Uses proper RTP
     * sequencing (txSequence/txTimestamp) so captureLoop() can take
     * over seamlessly when AudioRecord finally initializes.
     */
    override fun sendSilence(durationMs: Long, isActive: () -> Boolean) {
        val intervalMs = 20L  // one RTP frame = 20ms
        val end = System.currentTimeMillis() + durationMs

        val silencePayload = RtpSilencePayload.create(payloadType)

        while (System.currentTimeMillis() < end && isActive()) {
            val destAddr = latchedAddr ?: remoteInet
            if (destAddr == null) {
                // Remote address unresolved: skip sending, keep pacing.
                Thread.sleep(intervalMs)
                continue
            }
            try {
                val destPort = if (latchedAddr != null) latchedPort else remotePort

                val packet = RtpPacket(payloadType, txSequence, txTimestamp, txSsrc, silencePayload)
                val data = packet.encode()
                socket?.send(DatagramPacket(data, data.size, destAddr, destPort))

                txSequence = (txSequence + 1) and 0xFFFF
                txPacketCount++
                txTimestamp += 160  // 20ms at 8000Hz RTP clock
            } catch (e: Exception) {
                if (isActive()) Log.w(TAG, "Silence RTP send error: ${e.message}")
            }
            Thread.sleep(intervalMs)
        }
    }

    override fun sendPcmFrame(pcm: ByteArray, length: Int, sampleRate: Int) {
        val frame = if (length == pcm.size) pcm else pcm.copyOf(length)
        val encoded = encodePcm(frame, sampleRate)
        if (txPacketCount < 3) {
            val hexHead = encoded.take(16).joinToString(" ") { "%02X".format(it) }
            val pcmHex = frame.take(32).joinToString(" ") { "%02X".format(it) }
            val (rawCaptureRms, captureRms) = captureLevels?.invoke() ?: (0 to 0)
            Log.i(TAG, "TX#$txPacketCount: rawRMS=$rawCaptureRms capRMS=$captureRms pcm=[$pcmHex] enc=[$hexHead]")
            if (txPacketCount == 0L) firstTx = "capRMS=$captureRms enc=$hexHead"
        }
        val destAddr = latchedAddr ?: remoteInet ?: return
        val destPort = if (latchedAddr != null) latchedPort else remotePort
        val packet = RtpPacket(payloadType, txSequence, txTimestamp, txSsrc, encoded)
        val data = packet.encode()
        socket?.send(DatagramPacket(data, data.size, destAddr, destPort))
        txSequence = (txSequence + 1) and 0xFFFF
        txPacketCount++
        txTimestamp += 160
    }

    override fun trimPlaybackQueue(max: Int) {
        while (jitterBuffer.size > max) {
            jitterBuffer.poll()
        }
    }

    override fun pollPlaybackPcm(timeoutMs: Long): ByteArray? {
        val encoded = jitterBuffer.poll(timeoutMs, TimeUnit.MILLISECONDS) ?: return null
        return decodePayload(encoded)
    }

    /** Encode captured PCM16 mono at [captureRate] Hz into the negotiated codec payload. */
    internal fun encodePcm(pcm: ByteArray, captureRate: Int): ByteArray = when (payloadType) {
        RtpPacket.PT_G722 -> {
            val pcm16k = if (captureRate == 8000) Pcm16Resample.upsample8kTo16k(pcm) else pcm
            g722Encoder.encode(pcm16k)
        }
        RtpPacket.PT_PCMA -> if (captureRate == 8000) PcmaCodec.encode8k(pcm) else PcmaCodec.encode(pcm)
        else -> {
            val pcm16k = if (captureRate == 8000) Pcm16Resample.upsample8kTo16k(pcm) else pcm
            g722Encoder.encode(pcm16k)
        }
    }

    /** Decode based on codec.  G.722 outputs 16 kHz natively;
     *  PCMA always decodes to 8 kHz (playbackSampleRate==8000). */
    internal fun decodePayload(encoded: ByteArray): ByteArray = when (payloadType) {
        RtpPacket.PT_G722 -> g722Decoder.decodeToBytes(encoded)
        RtpPacket.PT_PCMA -> {
            if (playbackSampleRate == 8000) PcmaCodec.decode8k(encoded)
            else PcmaCodec.decode(encoded)
        }
        else -> g722Decoder.decodeToBytes(encoded)
    }

    internal fun enqueuePayload(payload: ByteArray) {
        if (!jitterBuffer.offer(payload)) {
            jitterBuffer.poll() // drop oldest
            jitterBuffer.offer(payload)
        }
    }

    // ── Receive: RTP recv → jitter buffer ───────────────

    private fun receiveLoop() {
        val buf = ByteArray(4096)
        while (sessionActive()) {
            try {
                val packet = DatagramPacket(buf, buf.size)
                socket?.receive(packet) ?: break
                val rtp = RtpPacket.decode(buf, packet.length) ?: continue

                // Symmetric RTP: latch onto the actual source address
                if (latchedAddr == null) {
                    latchedAddr = packet.address
                    latchedPort = packet.port
                    Log.i(TAG, "Symmetric RTP: latched to ${packet.address.hostAddress}:${packet.port}")
                }

                lastRtpReceivedTime = System.currentTimeMillis()
                rxPacketCount++
                // Log first packet details for debugging
                if (rxPacketCount == 1L) {
                    val hexHead = rtp.payload.take(16).joinToString(" ") { "%02X".format(it) }
                    firstRx = "pt=${rtp.payloadType} len=${rtp.payload.size} hex=$hexHead"
                    Log.i(TAG, "First RX: $firstRx")
                }
                if (rtp.payloadType == payloadType || rtp.payloadType == RtpPacket.PT_PCMA || rtp.payloadType == RtpPacket.PT_G722) {
                    enqueuePayload(rtp.payload)
                }
            } catch (_: SocketTimeoutException) {
                // normal
            } catch (e: Exception) {
                if (sessionActive()) Log.e(TAG, "Receive error: ${e.message}")
            }
        }
    }

    companion object {
        private const val TAG = "RtpSession"

        /** Playback (decode) rate matches codec output rate.  G.722 decodes to 16 kHz. */
        internal fun sampleRateFor(payloadType: Int): Int = when (payloadType) {
            RtpPacket.PT_PCMA, RtpPacket.PT_PCMU -> 8000
            else -> 16000  // G.722
        }
    }
}
