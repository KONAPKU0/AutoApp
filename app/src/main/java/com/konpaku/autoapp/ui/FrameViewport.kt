package com.konpaku.autoapp.ui

import kotlin.math.roundToInt

/** The gesture layer stays in screen pixels. Only its child image and overlays transform. */
internal data class FrameViewport(val scale: Float = 1f, val dx: Float = 0f, val dy: Float = 0f) {
    fun adjust(width: Int, height: Int, zoom: Float, panX: Float, panY: Float,
               pivotX: Float = width / 2f, pivotY: Float = height / 2f): FrameViewport {
        if (width <= 0 || height <= 0 || !zoom.isFinite() || zoom <= 0f) return this
        val next = (scale * zoom).coerceIn(1f, 8f)
        val factor = next / scale
        fun axis(old: Float, pivot: Float, pan: Float, size: Int): Float {
            val distance = pivot - size / 2f
            val bound = size * (next - 1f) / 2f
            return (distance + (old - distance) * factor + pan).coerceIn(-bound, bound)
        }
        return FrameViewport(next, axis(dx, pivotX, panX, width), axis(dy, pivotY, panY, height))
    }

    fun x(value: Float, screen: Int, original: Int) = coordinate(value, dx, screen, original)
    fun y(value: Float, screen: Int, original: Int) = coordinate(value, dy, screen, original)

    private fun coordinate(value: Float, shift: Float, screen: Int, original: Int): Int {
        if (screen <= 0) return 0
        val logical = (value - shift - screen / 2f) / scale + screen / 2f
        return (logical * original / screen).roundToInt().coerceIn(0, original)
    }
}
