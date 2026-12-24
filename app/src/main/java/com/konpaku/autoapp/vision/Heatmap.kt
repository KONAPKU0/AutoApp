package com.konpaku.autoapp.vision

import kotlin.math.abs
import kotlin.math.roundToInt

/** Local, unscaled template top-left coordinates. The UI translates these into game pixels. */
internal data class HeatPeak(val x: Int, val y: Int, val score: Float)

internal class Heatmap private constructor(
    val width: Int, val height: Int, val argb: IntArray, val peaks: List<HeatPeak>
) {
    val gap: Float? get() = if (peaks.size > 1) peaks[0].score - peaks[1].score else null

    companion object {
        /** Preserve isolated peaks under enlargement. Suppress the same footprint as findPeak. */
        fun fromScores(scores: FloatArray, cols: Int, scale: Int, dx: Int, dy: Int): Heatmap {
            require(cols > 0 && scores.isNotEmpty() && scores.size % cols == 0 &&
                scale in 1..4 && dx >= 0 && dy >= 0)
            val rows = scores.size / cols
            val width = ((cols-1).toFloat()/scale).roundToInt()+1
            val height = ((rows-1).toFloat()/scale).roundToInt()+1
            val pixels = IntArray(width*height)
            val winners = mutableListOf<Int>()
            val peaks = mutableListOf<HeatPeak>()
            for (rank in 0..2) {
                var winner = -1
                var top = 0f
                for (i in scores.indices) {
                    val value = scores[i]
                    if (!value.isFinite() || value <= 0f || value > 1.0005f) continue
                    val x = i % cols
                    val y = i / cols
                    if (rank == 0 && value >= .25f) {
                        val j = (y.toFloat()/scale).roundToInt()*width + (x.toFloat()/scale).roundToInt()
                        val strength = (value*255).roundToInt().coerceAtMost(255)
                        if (strength > pixels[j]) pixels[j] = strength
                    }
                    if (value <= top) continue
                    var neighbor = false
                    for (k in winners.indices) {
                        val p = winners[k]
                        if (abs(p % cols - x) <= dx && abs(p / cols - y) <= dy) {
                            neighbor = true
                            break
                        }
                    }
                    if (!neighbor) { winner = i; top = value }
                }
                if (winner < 0 || rank > 0 && top < .25f) break
                winners.add(winner)
                peaks.add(HeatPeak(((winner % cols).toFloat()/scale).roundToInt(),
                    ((winner / cols).toFloat()/scale).roundToInt(),top.coerceAtMost(1f)))
            }
            for (i in pixels.indices) {
                val v = pixels[i]
                pixels[i] = when {
                    v == 0 -> 0
                    v < 153 -> ((v-44) shl 24) or 0x00baff
                    v < 204 -> (v shl 24) or 0xffcd26
                    else -> (216 shl 24) or 0xff3828
                }
            }
            return Heatmap(width,height,pixels,peaks)
        }
    }
}

/** Across otherwise equivalent masks, avoid overfitting a perfect score on a lookalike. */
internal fun maskQuality(scores: List<Float>, minLead: Float): Float =
    scores.min() + scores.average().toFloat() * .05f + minLead.coerceIn(0f,.20f) * .12f
