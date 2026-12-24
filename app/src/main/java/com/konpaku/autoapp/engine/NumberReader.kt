package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.Rect
import com.konpaku.autoapp.data.Enhancement
import com.konpaku.autoapp.data.NumberPart
import com.konpaku.autoapp.data.Region
import com.konpaku.autoapp.data.parseQuantity
import com.konpaku.autoapp.vision.Vision

/** The crop must contain just one horizontal quantity. OCR can split a fraction into tokens. */
internal fun Vision.quantity(frame: Bitmap, area: Region, part: NumberPart): Int? {
    val tokens = readEnhanced(frame, Rect(area.left,area.top,area.right,area.bottom),
        Enhancement(scale = 2)).sortedBy { it.box.left }
    if (tokens.isEmpty() || tokens.any { it.score < .80f }) return null
    if (tokens.maxOf { it.box.top } >= tokens.minOf { it.box.bottom }) return null
    return part.parseQuantity(tokens.joinToString(" ") { it.text })
}
