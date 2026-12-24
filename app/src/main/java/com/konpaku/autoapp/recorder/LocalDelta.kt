package com.konpaku.autoapp.recorder

import com.konpaku.autoapp.data.Region
import kotlin.math.abs

/** A proposed region is evidence to show the user, never itself an authorization to click. */
internal data class LocalDelta(val box: Region, val title: String, val percent: Int)

internal fun deltaDistance(a: Int, b: Int) =
    abs((a and 255) - (b and 255)) + abs((a shr 8 and 255) - (b shr 8 and 255)) +
        abs((a shr 16 and 255) - (b shr 16 and 255))

private fun chroma(c: Int): Int {
    val r = c shr 16 and 255
    val g = c shr 8 and 255
    val b = c and 255
    return maxOf(r,g,b) - minOf(r,g,b)
}

/**
 * Compare two observations on each side of the gesture where available. Only small,
 * repeatable within-page changes are useful. Large scene cuts belong to page recognition.
 * [pixels] are on a half-resolution grid and use the same RGB distance as CHANGED.
 */
internal fun stableDeltas(
    width: Int, height: Int, x: Int, y: Int,
    before: IntArray, after: IntArray, witness: IntArray?, prior: IntArray? = null
): List<LocalDelta> {
    val w = width / 2
    val h = height / 2
    if (w < 16 || h < 16 || witness == null || before.size != w*h || after.size != w*h ||
        witness.size != w*h || prior != null && prior.size != w*h) return emptyList()
    val cols = (w+3)/4
    val rows = (h+3)/4
    val tiles = IntArray(cols * rows)
    var global = 0
    for (i in before.indices) {
        if (deltaDistance(before[i], after[i]) < 100) continue
        global++
        if (deltaDistance(witness[i], after[i]) <= 54 && deltaDistance(before[i], witness[i]) >= 100 &&
            (prior == null || deltaDistance(prior[i], before[i]) <= 54)) {
            tiles[i / w / 4 * cols + (i % w) / 4]++
        }
    }
    if (global > before.size / 4) return emptyList()
    val queue = IntArray(tiles.size)
    val candidates = mutableListOf<Pair<Int, LocalDelta>>()
    for (start in tiles.indices) {
        if (tiles[start] < 4) continue
        var lowX = cols
        var highX = 0
        var lowY = rows
        var highY = 0
        var n = 1
        var at = 0
        queue[0] = start
        tiles[start] = 0
        while (at < n) {
            val i = queue[at++]
            val u = i % cols
            val v = i / cols
            lowX = minOf(lowX,u)
            lowY = minOf(lowY,v)
            highX = maxOf(highX,u)
            highY = maxOf(highY,v)
            for (nx in maxOf(0,u-1)..minOf(cols-1,u+1))
                for (ny in maxOf(0,v-1)..minOf(rows-1,v+1)) {
                    val j = ny * cols + nx
                    if (tiles[j] >= 4) {
                        queue[n++] = j
                        tiles[j] = 0
                    }
                }
        }
        if (n < 2) continue
        val left = maxOf(0,lowX*4 - 2)
        val right = minOf(w,highX*4 + 6)
        val top = maxOf(0,lowY*4 - 2)
        val bottom = minOf(h,highY*4 + 6)
        val dx = maxOf(0, left*2 - x, x - right*2)
        val dy = maxOf(0, top*2 - y, y - bottom*2)
        // Include neighbouring controls (e.g. a slider beside a maximum button).
        if (dx > width/2 || dy > height/3 || right-left > w*2/3 || bottom-top > h/3) continue
        val total = (right-left) * (bottom-top)
        if (total > w*h/10) continue
        var changed = 0
        var unstable = 0
        var desaturated = 0
        for (v in top until bottom) for (u in left until right) {
            val i = v*w+u
            if (deltaDistance(witness[i], after[i]) > 64 ||
                prior != null && deltaDistance(prior[i], before[i]) > 64) unstable++
            if (deltaDistance(before[i], after[i]) >= 100 && deltaDistance(before[i], witness[i]) >= 100) {
                changed++
                if (chroma(before[i]) - chroma(after[i]) >= 45 && chroma(after[i]) <= 50) desaturated++
            }
        }
        if (changed < 16 || changed * 100 < total * 12 || unstable * 100 > total * 4) continue
        val title = when {
            desaturated * 2 > changed -> "按钮变灰"
            right-left >= 3*(bottom-top) -> "横条变化"
            bottom-top >= 3*(right-left) -> "竖条变化"
            else -> "局部状态变化"
        }
        val score = minOf(changed, 400) + changed*100/total + (if (desaturated*2 > changed) 180 else 0) - dx - dy
        candidates += score to LocalDelta(Region(left*2,top*2,right*2,bottom*2), title, changed*100/total)
    }
    return candidates.sortedByDescending { it.first }.take(5).map { it.second }
}
