package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.Region
import com.konpaku.autoapp.data.Step

/** Do not extrapolate outside the label or across an OCR split/merge. */
internal fun Step.recordedTextHit(now: Region): Hit? {
    val old = textAnchor ?: return null
    fun axis(p: Int, a: Int, b: Int, start: Int, end: Int): Int? {
        val width = b.toLong() - a
        val current = end.toLong() - start
        if (p !in a until b || current * 3 < width * 2 || current * 2 > width * 3) return null
        return (start + (p.toLong() - a) * current / width).toInt()
    }
    return Hit(axis(x, old.left, old.right, now.left, now.right) ?: return null,
        axis(y, old.top, old.bottom, now.top, now.bottom) ?: return null)
}
