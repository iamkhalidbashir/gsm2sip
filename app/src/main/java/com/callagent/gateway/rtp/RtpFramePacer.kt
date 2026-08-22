package com.callagent.gateway.rtp

internal class RtpFramePacer(
    private val frameDurationNanos: Long = 20_000_000L,
    private val nowNanos: () -> Long = System::nanoTime,
    private val sleepNanos: (Long) -> Unit = ::sleepPrecisely,
) {
    private var nextDeadline: Long? = null

    fun awaitNextFrame() {
        val now = nowNanos()
        val deadline = nextDeadline
        if (deadline == null) {
            nextDeadline = now + frameDurationNanos
            return
        }
        if (now < deadline) {
            sleepNanos(deadline - now)
            nextDeadline = deadline + frameDurationNanos
        } else {
            nextDeadline = now + frameDurationNanos
        }
    }

    private companion object {
        fun sleepPrecisely(durationNanos: Long) {
            Thread.sleep(
                durationNanos / 1_000_000L,
                (durationNanos % 1_000_000L).toInt(),
            )
        }
    }
}
