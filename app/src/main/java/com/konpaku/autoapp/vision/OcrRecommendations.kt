package com.konpaku.autoapp.vision

import android.graphics.Bitmap
import com.konpaku.autoapp.data.Binarize
import com.konpaku.autoapp.data.Enhancement
import com.konpaku.autoapp.data.MaskGrid
import com.konpaku.autoapp.engine.normalized
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal val ocrPresets = listOf(
    "原图" to Enhancement(),
    "小字" to Enhancement(scale=2,sharpen=true),
    "低对比" to Enhancement(scale=2,gray=true,clahe=true),
    "暗底白字" to Enhancement(scale=2,invert=true,gray=true),
    "复杂背景" to Enhancement(scale=2,denoise=true,binary=Binarize.OTSU),
    "细字" to Enhancement(scale=2,gray=true,stroke=1)
)

/** Rank local readings, rewarding agreement across independent transformations.
 *  Callers choose a crop before analysis. This never rewrites the user's target. */
internal suspend fun Vision.recommendOcr(
    source: Bitmap, expected: String = "", quick: Boolean = false
): Pair<String, Enhancement>? = withContext(Dispatchers.Default) {
    val wanted = expected.split('|').map(::normalized).filter(String::isNotEmpty)
    val results = mutableListOf<Reading>()
    val options = if (quick) ocrPresets.take(3) else ocrPresets
    for ((index,option) in options.withIndex()) {
        ensureActive()
        val lines = readEnhanced(source,null,option.second)
        for (label in lines) {
            val text = normalized(label.text)
            if (text.isBlank() || (wanted.isNotEmpty() && wanted.none { it in text })) continue
            if (text.length == 1 && wanted.isEmpty() && label.score < .88f) continue
            results.add(Reading(index,text,label.score))
        }
    }
    val best = bestReading(results,wanted)
    best?.let { ocrPresets[it] }
}

internal data class Reading(val preset: Int, val text: String, val score: Float)

private fun Bitmap.maskCells(): IntArray {
    val scaled = Bitmap.createScaledBitmap(this,MaskGrid.WIDTH,MaskGrid.HEIGHT,true)
    return try {
        IntArray(scaled.width*scaled.height).also {
            scaled.getPixels(it,0,scaled.width,0,0,scaled.width,scaled.height)
        }
    } finally { if (scaled !== this) scaled.recycle() }
}

internal fun suggestMask(source: Bitmap, alternatives: List<Bitmap>): String =
    MaskGrid.changes(source.maskCells(),alternatives.take(5).map { it.maskCells() }).encode()

internal fun bestReading(readings: List<Reading>, wanted: List<String>): Int? {
    val hits = readings.filter { it.score >= .65f && (wanted.isEmpty() || wanted.any(it.text::contains)) }
    val agreement = hits.groupBy { it.text }.mapValues { (_,group) -> group.distinctBy { it.preset }.size }
    return hits.maxByOrNull { reading ->
        val confirmations = (agreement.getValue(reading.text)-1).coerceAtMost(2)
        val exact = if (reading.text in wanted) .05f else 0f
        reading.score + confirmations*.04f + exact - reading.preset*.002f
    }?.preset
}
