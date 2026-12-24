package com.konpaku.autoapp.vision

import android.graphics.Bitmap
import android.graphics.Rect
import com.konpaku.autoapp.data.Enhancement
import com.konpaku.autoapp.data.MaskGrid
import com.konpaku.autoapp.data.Region
import kotlin.math.abs

internal data class IconProfile(
    val settings: Enhancement,
    val scores: List<Float>,
    val originalScores: List<Float>,
    val unique: Boolean,
    val method: String,
    val minLead: Float = 0f,
)

private data class Observation(val frame: Bitmap, val left: Int, val top: Int)

/** Compare the same region under several renderings. All matches, including the original
 * sample, must be unique and close to independently registered landmarks. The optimizer
 * can only change image settings; it does not move a crop or a tap. */
internal fun Vision.optimizeIcon(
    frame: Bitmap, box: Region, samples: List<Bitmap>, search: Region,
    base: Enhancement = Enhancement(), threshold: Float = .90f,
    // Offline comparison visits every valid rendering. Live calls retain the fast path.
    onCandidate: ((IconProfile) -> Unit)? = null,
): IconProfile? {
    val w = box.right - box.left
    val h = box.bottom - box.top
    if (base.autoMaskDisabled || threshold !in 0f..1f || w < 12 || h < 8 || w.toLong() * h > 600_000 ||
        search.left < 0 || search.top < 0 || search.right > frame.width || search.bottom > frame.height ||
        box.left < search.left || box.top < search.top || box.right > search.right || box.bottom > search.bottom)
        return null
    val source = IntArray(w*h)
    frame.getPixels(source, 0, w, box.left, box.top, w, h)
    val features = IconFeatures(w, h, source)
    if (!features.distinct) return null
    val observations = mutableListOf(Observation(frame, box.left, box.top))
    val samplesGrid = mutableListOf<IntArray>()
    val left = maxOf(search.left, box.left - 6)
    val top = maxOf(search.top, box.top - 6)
    val width = minOf(search.right, box.right + 6) - left
    val height = minOf(search.bottom, box.bottom + 6) - top
    val buffer = IntArray(width * height)
    for (sample in samples.take(5)) {
        if (sample === frame || sample.isRecycled || sample.width != frame.width || sample.height != frame.height)
            continue
        sample.getPixels(buffer, 0, width, left, top, width, height)
        val (x, y) = features.align(buffer, width, box.left - left, box.top - top) ?: continue
        samplesGrid += features.grid(buffer, width, x, y)
        observations += Observation(sample, left + x, top + y)
    }
    val manual = if (base.weighted) MaskGrid.empty else MaskGrid.decode(base.mask)
    val masks = features.masks(samplesGrid, manual)
    if (masks.isEmpty()) return null
    val bounds = Rect(search.left, search.top, search.right, search.bottom)
    val template = Bitmap.createBitmap(frame, box.left, box.top, w, h)
    try {
        fun Observation.agrees(hit: Label) = abs(this.left - hit.box.left) <= 2 && abs(this.top - hit.box.top) <= 2
        val original = observations.map { observation ->
            match(observation.frame, template, bounds)?.takeIf { observation.agrees(it) }?.score ?: 0f
        }
        var best: IconProfile? = null
        var highest = Float.NEGATIVE_INFINITY
        for (mask in masks) {
            val settings = base.withoutAutoMask().copy(mask = mask.encode(), weighted = true)
            val variants = listOf(
                settings to "彩色加权",
                settings.copy(iconGray = true) to "灰度加权",
                settings.copy(iconContrast = true) to "对比度加权",
                settings.copy(edges = true) to "轮廓加权",
            )
            for ((rule, description) in variants) {
                val scores = mutableListOf<Float>()
                var lead = Float.POSITIVE_INFINITY
                for (observation in observations) {
                    val hit = matchEnhanced(observation.frame, template, bounds, rule) ?: break
                    if (!hit.score.isFinite() || hit.score < maxOf(.88f, threshold) ||
                        !observation.agrees(hit) || !hit.secondScore.isFinite() || hit.secondScore >= hit.score - .055f) break
                    scores += hit.score
                    lead = minOf(lead, hit.score - hit.secondScore)
                }
                if (scores.size != observations.size) continue
                val kind = if (samplesGrid.isEmpty()) "单帧" else "多帧对齐"
                val profile = IconProfile(rule, scores, original, true, "$kind · $description", lead)
                onCandidate?.invoke(profile)
                val quality = scores.min() + scores.average().toFloat() * .05f
                if (quality > highest + .001f) {
                    highest = quality
                    best = profile
                }
                // Avoid additional expensive image transforms when the colour rule is definitive.
                if (onCandidate == null && scores.min() > .991f) return best
            }
        }
        return best
    } finally {
        if (template !== frame) template.recycle()
    }
}
