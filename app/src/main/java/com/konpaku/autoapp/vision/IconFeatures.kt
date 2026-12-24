package com.konpaku.autoapp.vision

import com.konpaku.autoapp.data.MaskGrid
import kotlin.math.abs

private const val WIDTH = MaskGrid.WIDTH
private const val HEIGHT = MaskGrid.HEIGHT
private const val SIZE = WIDTH * HEIGHT

private fun difference(a: Int, b: Int): Int = maxOf(
    abs(((a ushr 16) and 255) - ((b ushr 16) and 255)),
    abs(((a ushr 8) and 255) - ((b ushr 8) and 255)),
    abs((a and 255) - (b and 255))
)

/** A local registration problem: only strong landmarks inside the template can vote.
 * Sampling one landmark per cell keeps work bounded even for large user-selected crops. */
internal class IconFeatures(private val width: Int, private val height: Int, pixels: IntArray) {
    private val source = pixels
    private val landmarks = buildList {
        val stride = maxOf(2, width / 18, height / 12)
        for (y in 1 until height - 1 step stride) for (x in 1 until width - 1 step stride) {
            var best = 29
            var at = -1
            for (row in y until minOf(y + stride, height - 1))
                for (col in x until minOf(x + stride, width - 1)) {
                    val i = row * width + col
                    val strength = maxOf(difference(source[i - 1], source[i + 1]),
                        difference(source[i - width], source[i + width]))
                    if (strength > best) { best = strength; at = i }
                }
            if (at >= 0) add(at)
        }
    }.toIntArray()

    val distinct get() = landmarks.size >= 6

    /** Returns the top left corner in a crop padded by a few pixels, or null for a different icon. */
    fun align(other: IntArray, stride: Int, originX: Int, originY: Int): Pair<Int, Int>? {
        if (!distinct) return null
        var best = 0
        var location: Pair<Int, Int>? = null
        for (y in 0..other.size / stride - height) for (x in 0..stride - width) {
            var votes = 0
            for (i in landmarks) {
                val at = (y + i / width) * stride + x + i % width
                if (difference(source[i], other[at]) > 35) continue
                // Require the shape as well as the color of the landmark.
                val horizontal = minOf(difference(source[i-1], other[at-1]), 72) +
                    minOf(difference(source[i+1], other[at+1]), 72)
                val vertical = minOf(difference(source[i-width], other[at-stride]), 72) +
                    minOf(difference(source[i+width], other[at+stride]), 72)
                if (horizontal + vertical <= 155) votes += 4 + (155 - horizontal - vertical) / 50
            }
            val score = votes - abs(x-originX) - abs(y-originY)
            if (score > best) {
                best = score
                location = x to y
            }
        }
        return location?.takeIf { best >= maxOf(22, landmarks.size * 2) }
    }

    /** Use the same normalized grid as the mask brush, regardless of the actual template size. */
    fun grid(pixels: IntArray = source, stride: Int = width, left: Int = 0, top: Int = 0) =
        IntArray(SIZE) { i ->
            // Inverse of OpenCV's nearest-neighbour mapping when a small crop is enlarged.
            val x = ((i % WIDTH * width + WIDTH - 1) / WIDTH).coerceAtMost(width - 1)
            val y = ((i / WIDTH * height + HEIGHT - 1) / HEIGHT).coerceAtMost(height - 1)
            pixels[(y + top) * stride + x + left]
        }

    /** Separate persistent edges from moving texture. A static frame can still omit flat
     * background, but never by masking away most of a target or erasing its only details. */
    fun masks(samples: List<IntArray>, manual: MaskGrid): List<MaskGrid> {
        if (!distinct) return emptyList()
        val sourceCells = grid()
        val moving = BooleanArray(SIZE)
        for (sample in samples) {
            val changed = BooleanArray(SIZE) { difference(sourceCells[it], sample[it]) >= 27 }
            for (i in changed.indices) {
                if (!changed[i]) continue
                val x = i % WIDTH
                val y = i / WIDTH
                var nearby = 0
                for (r in maxOf(0,y-1)..minOf(HEIGHT-1,y+1))
                    for (c in maxOf(0,x-1)..minOf(WIDTH-1,x+1))
                        if (changed[r*WIDTH+c]) nearby++
                if (nearby >= 3) moving[i] = true
            }
        }
        val excluded = BooleanArray(SIZE) { moving[it] || manual.masked(it) }
        if (excluded.count { it } * 4 > SIZE * 3) return emptyList()
        val distance = IntArray(SIZE) { SIZE }
        var edges = 0
        for (y in 1 until HEIGHT - 1) for (x in 1 until WIDTH - 1) {
            val i = y*WIDTH+x
            if (excluded[i]) continue
            // Count internal contrast only. A remaining flat color blob cannot identify an icon.
            fun detail(j: Int) = !excluded[j] && difference(sourceCells[i], sourceCells[j]) >= 32
            if (detail(i-1) || detail(i+1) || detail(i-WIDTH) || detail(i+WIDTH)) {
                distance[i] = 0
                edges++
            }
        }
        if (edges < 18) {
            // A solid glyph can be perfectly uniform inside its silhouette. Its persistent
            // contour can still locate it in edge mode; a flat patch cannot. Require a strong
            // boundary in both directions on every sample, not just a changing background.
            if (samples.isEmpty() || moving.none { it }) return emptyList()
            var horizontal = 0
            var vertical = 0
            for (y in 1 until HEIGHT - 1) for (x in 1 until WIDTH - 1) {
                val i = y*WIDTH+x
                if (excluded[i]) continue
                fun contour(j: Int) = moving[j] && difference(sourceCells[i], sourceCells[j]) >= 60 &&
                    samples.all { difference(it[i], it[j]) >= 60 }
                if (contour(i-1) || contour(i+1)) horizontal++
                if (contour(i-WIDTH) || contour(i+WIDTH)) vertical++
            }
            return if (horizontal >= 12 && vertical >= 20) listOf(MaskGrid.excluding(excluded)) else emptyList()
        }
        // Two-pass distance transform. Preserve a small band on both sides of every contour.
        for (i in distance.indices) {
            if (i >= WIDTH) distance[i] = minOf(distance[i], distance[i-WIDTH]+2)
            if (i % WIDTH != 0) distance[i] = minOf(distance[i], distance[i-1]+1)
        }
        for (i in distance.indices.reversed()) {
            if (i < SIZE-WIDTH) distance[i] = minOf(distance[i], distance[i+WIDTH]+2)
            if (i % WIDTH != WIDTH-1) distance[i] = minOf(distance[i], distance[i+1]+1)
        }
        val candidates = mutableListOf<MaskGrid>()
        if (moving.any { it }) {
            candidates += MaskGrid.excluding(excluded)
            // Translucent rims change less than the moving texture behind them. Keep the
            // original as a candidate and only widen the mask on repeated, local evidence.
            if (samples.size >= 2) {
                val rim = excluded.copyOf()
                var added = 0
                for (i in moving.indices) {
                    if (excluded[i]) continue
                    val x = i % WIDTH
                    val adjacent = (x > 0 && moving[i-1]) || (x+1 < WIDTH && moving[i+1]) ||
                        (i >= WIDTH && moving[i-WIDTH]) || (i+WIDTH < SIZE && moving[i+WIDTH])
                    if (adjacent && samples.count { difference(sourceCells[i], it[i]) >= 12 } >= 2) {
                        rim[i] = true
                        added++
                    }
                }
                if (added >= 6 && rim.count { it }*4 <= SIZE*3) candidates += MaskGrid.excluding(rim)
            }
        }
        for (limit in intArrayOf(9, 15, 25, 40)) {
            val shape = MaskGrid.excluding(BooleanArray(SIZE) { excluded[it] || distance[it] > limit })
            if (shape.usable) {
                if (shape.covered > (candidates.firstOrNull()?.covered ?: manual.covered) + SIZE / 100)
                    candidates += shape
                break
            }
        }
        // High-detail crops can consist entirely of foreground. Keep the entire image weighted.
        if (candidates.isEmpty()) candidates += manual
        return candidates
    }
}
