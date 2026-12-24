package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import com.konpaku.autoapp.data.*
import kotlin.math.abs

internal data class ListWord(val text: String, val x: Int, val y: Int)

internal fun Region.includes(x: Int, y: Int) = x in left until right && y in top until bottom

/** The first match locates the item. Only the associated row may supply the final touch. */
internal fun ListSearch.destination(x: Int, y: Int, labels: List<ListWord>): Hit? {
    if (!area.includes(x,y)) return null
    return when (action) {
        ListAction.TARGET -> Hit(x,y)
        ListAction.OFFSET -> Hit(x+dx,y+dy).takeIf { area.includes(it.x,it.y) }
        ListAction.ROW -> {
            val matches = labels.filter { area.includes(it.x,it.y) && abs(it.y - y) <= tolerance &&
                matchesText(it.text,button) }
            check(matches.size <= 1) { "同一行找到多个按钮，请缩小列表范围或行高容差" }
            matches.singleOrNull()?.let { Hit(it.x,it.y) }
        }
    }
}

internal fun ListSearch.swipe(): Step {
    val vertical = direction == ListDirection.UP || direction == ListDirection.DOWN
    val reverse = direction == ListDirection.UP || direction == ListDirection.LEFT
    val x = (area.left + area.right) / 2
    val y = (area.top + area.bottom) / 2
    val half = (if (vertical) area.bottom-area.top else area.right-area.left) * 3 / 10
    val points = (0..13).map { i ->
        val shift = (if (reverse) -1 else 1) * (i.coerceAtMost(12) - 6) * half / 6
        Point(when (i) { 0 -> 0; 13 -> 1; else -> 2 },
            if (vertical) x else x + shift, if (vertical) y + shift else y, 0, if (i==13) 420L else i*26L)
    }
    return Step("滑动列表",Kind.SWIPE,events=points)
}

/** Only the configured panel votes on stability. Unrelated animations must not block scrolling. */
internal fun Region.listSample(frame: Bitmap) = IntArray(32 * 24) { i ->
    val pixel = frame.getPixel(left + (2*(i%32)+1)*(right-left)/64, top + (2*(i/32)+1)*(bottom-top)/48)
    (((pixel shr 16) and 255)*3 + ((pixel shr 8) and 255)*6 + (pixel and 255))/10
}

internal enum class ListDecision { WAIT, MATCH, SWIPE, EDGE, LIMIT }

internal class ListCursor(private val rule: ListSearch) {
    var count = 0
        private set
    private var prior: IntArray? = null
    private var priorTime = 0L
    private var beforeSwipe: IntArray? = null
    private var priorHit: Hit? = null
    private var settleUntil = 0L
    private var reachedEdge = false

    private fun similar(a: IntArray, b: IntArray): Boolean =
        a.size == b.size && a.indices.count { abs(a[it] - b[it]) > 24 } * 100 <= a.size * 4

    fun resetObservation() {
        prior = null
        priorHit = null
    }

    fun afterSwipe(now: Long, before: IntArray) {
        check(count < rule.limit)
        count++
        beforeSwipe = before
        settleUntil = now + 550
        resetObservation()
    }

    fun observe(now: Long, panel: IntArray, hit: Hit?): ListDecision {
        if (now < settleUntil) return ListDecision.WAIT
        val previous = prior
        if (previous == null || !similar(previous,panel) || hit != priorHit) {
            priorTime = now
            prior = panel
            priorHit = hit
            return ListDecision.WAIT
        }
        if (now - priorTime < 120) return ListDecision.WAIT
        if (hit != null) return ListDecision.MATCH
        if (beforeSwipe?.let { similar(it,panel) } == true) reachedEdge = true
        if (reachedEdge) return ListDecision.EDGE
        if (count >= rule.limit) return ListDecision.LIMIT
        return ListDecision.SWIPE
    }
}
