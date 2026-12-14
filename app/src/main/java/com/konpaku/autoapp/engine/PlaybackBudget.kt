package com.konpaku.autoapp.engine

/** One script position includes repetitions, retries and recovery. The clock must be monotonic. */
internal class PlaybackBudget(val minutes: Int, startedAt: Long) {
    init { require(minutes > 0) }
    private var deadline = startedAt + minutes * 60_000L
    fun excludePause(pausedAt: Long, now: Long) {
        if (now > pausedAt) deadline += now - pausedAt
    }
    fun expired(now: Long) = now >= deadline
}
