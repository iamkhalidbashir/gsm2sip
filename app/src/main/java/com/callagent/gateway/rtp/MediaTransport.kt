package com.callagent.gateway.rtp

/**
 * Network side of a call's media path.  [RtpSession] owns the GSM audio engine
 * (capture, gating, playback, mixer routing) and exchanges PCM16 mono frames with
 * the remote peer exclusively through this interface.
 *
 * Implementations own all wire-format concerns (codecs, framing, addressing,
 * keepalive payloads, jitter buffering).  No wire-protocol concepts appear here.
 */
interface MediaTransport {
    /** Preferred PCM sample rate for captured audio handed to [sendPcmFrame]. */
    val captureSampleRate: Int

    /** Sample rate of the PCM16 mono frames returned by [pollPlaybackPcm]. */
    val playbackSampleRate: Int

    /** Frames sent so far (captured and silence). */
    val txFrameCount: Long

    /** Frames received so far. */
    val rxFrameCount: Long

    /** Human-readable description of the first received / sent frame, "" until seen. */
    val firstRxInfo: String
    val firstTxInfo: String

    /** Wall-clock ms of the last received frame (set at [beginMedia] until first receive). */
    val lastReceivedTimeMs: Long

    /** Frames currently queued for playback. */
    val playbackQueueSize: Int

    /** Reason for the most recent [start] failure, or null. */
    val startError: String?

    /**
     * Optional diagnostics hook: supplies (rawCaptureRms, captureRms) for transport
     * logging.  Transports that do not log capture levels ignore it.
     */
    var captureLevels: (() -> Pair<Int, Int>)?

    /**
     * Acquire local resources.  Returns false on failure (see [startError]).
     * May block the caller thread.  RTP binds its UDP socket here.  A transport that
     * must not talk to the peer before local audio is ready (the gateway media
     * socket) does no network I/O here and connects in [beginMedia] instead.
     */
    fun start(): Boolean

    /**
     * Called once after local audio is initialised and before the capture/playback
     * threads start: open the media path (RTP: NAT punch; gateway: connect the media
     * socket), reset [lastReceivedTimeMs] and begin receiving.  [isActive] reports
     * whether the owning session is running.
     */
    fun beginMedia(isActive: () -> Boolean)

    fun stop()

    /**
     * Send one captured 20 ms PCM16 mono frame ([length] bytes of [pcm]) that was
     * captured at [sampleRate] Hz.  [sampleRate] may differ from [captureSampleRate]
     * (e.g. 16 kHz capture with 8 kHz PCMA); the implementation must convert.
     */
    fun sendPcmFrame(pcm: ByteArray, length: Int, sampleRate: Int)

    /**
     * Send paced (20 ms) silence frames for [durationMs] while [isActive] holds.
     * Keeps the path alive while capture is unavailable.
     */
    fun sendSilence(durationMs: Long, isActive: () -> Boolean)

    /**
     * Wait up to [timeoutMs] for the next received frame and return it as decoded
     * PCM16 mono at [playbackSampleRate], or null on timeout.  Each non-null result
     * is exactly one 20 ms frame, so [trimPlaybackQueue] counts 20 ms frames.
     */
    fun pollPlaybackPcm(timeoutMs: Long): ByteArray?

    /** Drop the oldest queued playback frames until at most [max] remain. */
    fun trimPlaybackQueue(max: Int)
}
