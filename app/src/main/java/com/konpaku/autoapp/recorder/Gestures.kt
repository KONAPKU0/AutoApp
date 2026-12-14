package com.konpaku.autoapp.recorder

import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Point
import com.konpaku.autoapp.data.Step

/** Groups overlapping contacts into one replayable gesture. Times come from a monotonic clock. */
internal class Gestures {
    private val active = mutableSetOf<Int>()
    private val events = mutableListOf<Point>()
    private var started = 0L
    private var gap = 0L
    private var lastUp: Long? = null

    val touching: Boolean get() = active.isNotEmpty()

    fun reset() {
        active.clear()
        events.clear()
        lastUp = null
    }

    fun feed(action: Int, x: Int, y: Int, contact: Int, now: Long): Step? {
        if (action == 3) {
            reset()
            return null
        }
        if (contact !in 0..15) return null
        when (action) {
            0 -> {
                if (!touching) {
                    started = now
                    gap = lastUp?.let { (now - it).coerceAtLeast(0) } ?: 0L
                }
                if (!active.add(contact)) return null
            }
            1 -> if (!active.remove(contact)) return null
            2 -> if (contact !in active) return null
            else -> return null
        }
        events += Point(action, x, y, contact, (now - started).coerceAtLeast(0))
        if (touching) return null
        val first = events.first()
        val duration = events.last().atMs
        val (kind, title) = when {
            events.count { it.action == 0 } > 1 -> Kind.TRACE to "多指手势"
            events.any { (it.x - first.x).let { dx -> dx * dx } + (it.y - first.y).let { dy -> dy * dy } > 100 } ->
                Kind.SWIPE to "滑动"
            duration >= 500 -> Kind.LONG_PRESS to "长按"
            else -> Kind.TAP to "点击"
        }
        lastUp = now
        return Step(
            name = title, kind = kind, x = first.x, y = first.y, events = events.toList(),
            delayMs = gap, durationMs = duration,
        ).also { events.clear() }
    }
}
