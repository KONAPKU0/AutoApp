package com.konpaku.autoapp.recorder

import kotlin.math.abs

/** One cell per eight screen pixels. Constructed on the capture worker. The gesture thread
 * only inspects a small patch around the demonstrated point, never a JPEG or full bitmap. */
internal class TouchMap(val width: Int, val height: Int, private val rgb: IntArray) {
    init { require(width > 0 && height > 0 && rgb.size == width * height) }
    val bytes get() = rgb.size * Int.SIZE_BYTES
    val fingerprint = rgb.contentHashCode()

    /** A global fade may pass the ordinary scene-cut threshold, especially on dark screens. */
    fun sameLight(other: TouchMap): Boolean = width == other.width && height == other.height &&
        abs(light - other.light) < 18 && contrast >= 12 && other.contrast >= 12

    private val light: Int
    private val contrast: Int
    init {
        var total = 0L
        var low = 255
        var high = 0
        for (v in rgb) {
            val l = ((v shr 16 and 255) + 2*(v shr 8 and 255) + (v and 255))/4
            total += l
            low = minOf(low,l)
            high = maxOf(high,l)
        }
        light = (total / rgb.size).toInt()
        contrast = high - low
    }

    /** Negative means that even the target itself changed. Distance measures local variation
     * outside the centre. A blinking clock on the opposite side cannot count as evidence. */
    fun distance(other: TouchMap, x:Int, y:Int):Int {
        if (width != other.width || height != other.height || x !in 0 until width || y !in 0 until height)
            return -1
        var stable = 0
        var core = 0
        var change = 0
        for (j in maxOf(0,y-6)..minOf(height-1,y+6)) {
            for (i in maxOf(0,x-9)..minOf(width-1,x+9)) {
                val a = rgb[j*width+i]
                val b = other.rgb[j*width+i]
                val d = abs((a and 255)-(b and 255)) + abs((a shr 8 and 255)-(b shr 8 and 255)) +
                    abs((a shr 16 and 255)-(b shr 16 and 255))
                if (abs(i-x)<=1 && abs(j-y)<=1) {
                    core++
                    if (d<=90) stable++
                } else if (d>=45) change += minOf(d,255)
            }
        }
        return if (stable*2 < core) -1 else change
    }
}

/** An intervening incompatible frame bounds the page. Select the nearest independent
 * witness, then maximize minimum visual distance, with elapsed time breaking ties. */
internal fun diverseFrames(source: CapturedFrame, pool:List<CapturedFrame>, x:Int, y:Int,
                           limit:Int):List<CapturedFrame> {
    val reference = source.map ?: return emptyList()
    val choices = mutableListOf<CapturedFrame>()
    for (frame in pool.asReversed()) {
        val map = frame.map ?: break
        if (!reference.sameLight(map)) break
        val delta = reference.distance(map,x,y)
        if (delta<0) break
        if (delta>=180) choices += frame
    }
    val selected = mutableListOf<CapturedFrame>()
    while (choices.isNotEmpty() && selected.size<limit) {
        val item = if (selected.isEmpty()) choices.first() else choices.maxByOrNull { a ->
            val map = requireNotNull(a.map)
            val distance = selected.minOf { map.distance(requireNotNull(it.map),x,y) }
            if (distance < 180) Long.MIN_VALUE else minOf(reference.distance(map,x,y),distance)*4000L +
                selected.minOf { abs(it.time-a.time) }.coerceAtMost(3000)
        } ?: break
        if (selected.any { requireNotNull(it.map).distance(requireNotNull(item.map),x,y)<180 }) break
        selected += item
        choices.remove(item)
    }
    return selected.sortedByDescending { it.time }
}
