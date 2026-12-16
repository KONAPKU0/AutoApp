package com.konpaku.autoapp.recorder

import kotlin.math.abs

internal class CapturedFrame(val time: Long, val jpeg: ByteArray, val pixels: IntArray)

/**
 * One gesture at a time. Storage does not grow with loading time. Two earlier scene changes,
 * one late independent observation and the last frame can survive until the following DOWN.
 * Sample similarity is only a storage heuristic. It cannot prove that a tap worked.
 */
internal class FrameTimeline(
    val started: Long,
    private val source: IntArray?,
) {
    private val changes = ArrayDeque<CapturedFrame>(2)
    private var recent: CapturedFrame? = null
    private var previous: CapturedFrame? = null
    var latest: CapturedFrame? = null
        private set

    fun offer(frame: CapturedFrame) {
        val gap = frame.time - started
        if (gap <= 0 || frame.time <= (latest?.time ?: started)) return
        latest = frame
        val prior = recent
        if (prior == null || frame.time - prior.time >= 250L) {
            previous = prior
            recent = frame
        }
        if (gap < 180L || source?.let { similar(it, frame.pixels) } == true) return
        val last = changes.lastOrNull()
        if (last != null && (frame.time - last.time < 300L || similar(last.pixels, frame.pixels))) return
        if (changes.size == 2) changes.removeFirst()
        changes.addLast(frame)
    }

    /** Delay only the final capture, never block gestures while waiting for a game to load. */
    fun readyToFinish(): Boolean {
        val last = latest ?: return false
        return last.time - started >= 2_500L &&
            (changes.lastOrNull()?.let { last.time - it.time >= 450L } ?: false)
    }

    fun earlier(): List<CapturedFrame> {
        val end = latest ?: return emptyList()
        val witness = recent?.takeIf { end.time - it.time >= 200L } ?: previous
        // Include an independent sample even if JPEG bytes repeat. A static destination
        // still needs two observations. Deduplicate timestamps when a scene is the witness.
        return (changes + listOfNotNull(witness)).filter { end.time - it.time >= 140L }
            .distinctBy { it.time }.sortedBy { it.time }
    }

    private fun similar(a: IntArray, b: IntArray): Boolean {
        if (a.size != b.size || a.isEmpty()) return false
        var changed = 0
        for (i in a.indices) {
            val diff = abs((a[i] shr 16 and 255) - (b[i] shr 16 and 255)) +
                abs((a[i] shr 8 and 255) - (b[i] shr 8 and 255)) +
                abs((a[i] and 255) - (b[i] and 255))
            if (diff > 78 && ++changed * 100 >= a.size) return false
        }
        return true
    }
}
