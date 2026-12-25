package com.konpaku.autoapp.recorder

import kotlin.math.abs

internal class CapturedFrame(val time: Long, val jpeg: ByteArray, val pixels: IntArray, val map: TouchMap? = null)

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
    private var observedSince = 0L
    private var observations = 0
    var latest: CapturedFrame? = null
        private set

    fun offer(frame: CapturedFrame) {
        val gap = frame.time - started
        if (gap <= 0 || frame.time <= (latest?.time ?: started)) return
        if (observations == 0 || frame.time - requireNotNull(latest).time > 600L) {
            observedSince = frame.time
            observations = 0
        }
        observations++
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

    /** A hint only. A stationary game or a small UI reaction never authorizes another tap. */
    fun littleFeedback(): Boolean {
        val end = latest ?: return false
        return source != null && source.isNotEmpty() && source.size == end.pixels.size &&
            changes.isEmpty() && end.time - started >= 1_300 && observations >= 4 &&
            end.time - observedSince >= 900 && similar(source,end.pixels)
    }

    // A single jump followed by silence may just be a frozen splash. With no following
    // touch, wait for another transition and an independent observation of the landing.
    // This ends collection only. OutcomeExtractor still needs a distinct result marker.
    fun readyToFinish(): Boolean {
        val last = latest ?: return false
        return changes.size >= 2 && last.time - started >= 2_500L &&
            earlier().any { it.time >= changes.last().time && similar(it.pixels,last.pixels) } &&
            (changes.lastOrNull()?.let { last.time - it.time >= 450L } ?: false)
    }

    /** Manual target selection needs two recent independent observations after arming. */
    fun capturedPair(since: Long, now: Long): Boolean {
        val end = latest ?: return false
        if (now - end.time !in 0L..900L || end.time - since < 250L) return false
        return earlier().any { it.time >= since && end.time - it.time in 140L..950L }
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
