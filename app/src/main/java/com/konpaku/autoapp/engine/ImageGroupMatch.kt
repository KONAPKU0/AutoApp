package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.Rect
import com.konpaku.autoapp.data.Enhancement
import com.konpaku.autoapp.data.ImageGroup
import com.konpaku.autoapp.vision.Label
import com.konpaku.autoapp.vision.Vision
import kotlin.math.abs

/** A text anchor narrows the image search before matching. Repeated icons in different rows
 * can be separated, but two agreeing text/image pairs in different places are ambiguous. */
internal fun ImageGroup.locate(
    main: String, frame: Bitmap, labels: List<Label>, region: Rect?, settings: Enhancement,
    threshold: Float, vision: Vision, load: (String) -> Bitmap,
    onRejected: () -> Unit = {},
): Label? {
    val width = box.right - box.left
    val height = box.bottom - box.top
    val bounds = region ?: Rect(0,0,frame.width,frame.height)
    val areas = anchor?.let { word ->
        labels.asSequence().filter { it.score >= .80f && matchesText(it.text, word.text) }.mapNotNull {
            val x = it.box.centerX() - word.dx - width / 2
            val y = it.box.centerY() - word.dy - height / 2
            val roi = Rect(x - 16, y - 16, x + width + 16, y + height + 16)
            roi.takeIf { r -> r.intersect(bounds) && r.width() >= width && r.height() >= height }
        }.distinct().take(7).toList()
    } ?: listOf(bounds)
    if (areas.isEmpty() || areas.size > 6) return null
    var best: Label? = null
    var accepted: Rect? = null
    for (name in listOf(main) + extra) {
        val template = load(name)
        try {
            check(template.width == width && template.height == height) { "模板尺寸已改变，请重新框选" }
            for (area in areas) {
                // matchEnhanced also rejects repeated peaks for a plain, unmasked template.
                val hit = vision.matchEnhanced(frame,template,area,settings,threshold) ?: continue
                if (!hit.score.isFinite()) continue
                if (hit.score >= threshold) {
                    if (negative.isNotEmpty() && !vision.acceptAppearance(frame,hit.box,template,negative,load)) {
                        onRejected()
                        return null
                    }
                    val first = accepted
                    check(first == null || abs(first.left - hit.box.left) <= 3 &&
                        abs(first.top - hit.box.top) <= 3) { "多处图标同时命中，请缩小范围或更换定位文字" }
                    accepted = first ?: hit.box
                }
                if (hit.score > (best?.score ?: -1f)) best = hit
            }
        } finally { template.recycle() }
    }
    return best
}
