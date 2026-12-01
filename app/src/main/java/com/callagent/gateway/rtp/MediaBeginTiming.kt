package com.callagent.gateway.rtp

/** When [RtpSession] opens the media path relative to its audio threads. */
enum class MediaBeginTiming {
    /** RTP: before the capture / playback threads start (unchanged behaviour). */
    BEFORE_AUDIO_THREADS,

    /** Gateway: after the playback / injection path is ready. */
    AFTER_PLAYBACK_READY;

    companion object {
        fun select(connectAfterPlaybackReady: Boolean): MediaBeginTiming =
            if (connectAfterPlaybackReady) AFTER_PLAYBACK_READY else BEFORE_AUDIO_THREADS
    }
}
