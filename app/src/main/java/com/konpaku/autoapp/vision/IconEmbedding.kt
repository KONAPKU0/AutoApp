package com.konpaku.autoapp.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

/** Similarity is evidence about an existing candidate. It never locates a tap. */
internal data class IconSimilarity(val positive: Float, val negative: Float?) {
    val reject get() = negative != null && negative >= .85f && negative - positive >= .12f
    val ambiguous get() = !reject && (positive < .7f || negative != null && positive - negative < .12f)
}

/** Tiny metric network trained by tools/train_icon.py. Weights are immutable, buffers are local.
 * Encode a known crop once and reuse its vector. Only an already located region needs encoding. */
internal class IconEmbedding private constructor(private val weights: FloatArray,
                                                  private val hiddenSize:Int, private val outputSize:Int) {
    private val firstBias = INPUT * hiddenSize
    private val second = firstBias + hiddenSize
    private val secondBias = second + hiddenSize * outputSize
    companion object {
        private const val INPUT = 6 * 6 * 7
        private const val HIDDEN = 96
        const val DIM = 48
        private const val SEARCH_DIM = 96

        fun retrieval(context: Context): IconEmbedding? = runCatching {
            context.assets.open("visual/search.bin").use { decode(it.readBytes(),true) }
        }.getOrNull()

        fun load(context: Context): IconEmbedding? = runCatching {
            context.assets.open("visual/icon.bin").use { decode(it.readBytes()) }
        }.getOrNull()

        internal fun decode(bytes: ByteArray, search:Boolean = false): IconEmbedding? {
            val h = if(search) 256 else HIDDEN
            val d = if(search) SEARCH_DIM else DIM
            val count = (INPUT + 1) * h + (h + 1) * d
            if (bytes.size != 16 + 4 * count) return null
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val magic = if(search) 0x324e4349 else 0x314e4349
            if (buf.int != magic || buf.int != INPUT || buf.int != h || buf.int != d) return null
            val data = FloatArray(count)
            buf.asFloatBuffer().get(data)
            if (data.any { !it.isFinite() || abs(it) > 10f } || data.all { it == 0f }) return null
            return IconEmbedding(data,h,d)
        }

        fun compare(candidate: FloatArray, positives: List<FloatArray>,
                    negatives: List<FloatArray> = emptyList()): IconSimilarity? {
            if (candidate.size!=DIM && candidate.size!=SEARCH_DIM) return null
            fun unit(v: FloatArray) = v.size == candidate.size && dot(v,v) in .999f..1.001f
            if (positives.isEmpty() || !unit(candidate) || !positives.all(::unit) || !negatives.all(::unit)) return null
            fun best(group: List<FloatArray>) = group.maxOfOrNull { dot(candidate,it).coerceIn(-1f,1f) }
            return IconSimilarity(best(positives) ?: return null, best(negatives))
        }

        private fun dot(a: FloatArray, b: FloatArray, offset: Int = 0): Float {
            var sum = 0f
            for (i in a.indices) sum += a[i] * b[offset+i]
            return sum
        }
    }

    fun encode(bitmap: Bitmap, box: Rect? = null): FloatArray? {
        if (bitmap.isRecycled || bitmap.config == Bitmap.Config.HARDWARE) return null
        val left = box?.left ?: 0
        val top = box?.top ?: 0
        val w = box?.width() ?: bitmap.width
        val h = box?.height() ?: bitmap.height
        if (w !in 8..2048 || h !in 8..2048 || w*h > 600000 ||
            left !in 0..bitmap.width-w || top !in 0..bitmap.height-h) return null
        val pixels = IntArray(w*h)
        bitmap.getPixels(pixels,0,w,left,top,w,h)
        return encodePixels(pixels,w,h)
    }

    internal fun encodePixels(pixels: IntArray, w: Int, h: Int): FloatArray? {
        if (w !in 8..2048 || h !in 8..2048 || w*h != pixels.size) return null
        val pool = FloatArray(INPUT)
        val luma = IntArray(32*32)
        // Bilinear pixel centres in 1/64 px fixed point. No intermediate Bitmap or full-screen resize.
        for (y in 0..31) {
            val sy = ((2*y+1)*h-32).coerceIn(0,(h-1)*64)
            val y0 = sy shr 6
            val y1 = minOf(y0+1,h-1)
            val fy = sy and 63
            for (x in 0..31) {
                val sx = ((2*x+1)*w-32).coerceIn(0,(w-1)*64)
                val x0 = sx shr 6
                val x1 = minOf(x0+1,w-1)
                val fx = sx and 63
                val tl = pixels[y0*w+x0]
                val tr = pixels[y0*w+x1]
                val bl = pixels[y1*w+x0]
                val br = pixels[y1*w+x1]
                fun channel(shift: Int): Int {
                    val a = ((tl ushr shift) and 255)*(64-fx) + ((tr ushr shift) and 255)*fx
                    val b = ((bl ushr shift) and 255)*(64-fx) + ((br ushr shift) and 255)*fx
                    return (a*(64-fy) + b*fy + 2048) shr 12
                }
                val r = channel(16)
                val g = channel(8)
                val b = channel(0)
                luma[y*32+x] = (77*r+150*g+29*b) shr 8
                if (x in 1..30 && y in 1..30) {
                    val cell = ((y-1)/5*6+(x-1)/5)*7
                    pool[cell] += r.toFloat()
                    pool[cell+1] += g.toFloat()
                    pool[cell+2] += b.toFloat()
                }
            }
        }
        var strong = 0
        for (y in 1..30) for (x in 1..30) {
            val i = y*32+x
            val dx = luma[i+1] - luma[i-1]
            val dy = luma[i+32] - luma[i-32]
            val d = minOf(abs(dx),abs(dy))
            if (maxOf(abs(dx),abs(dy)) >= 16) strong++
            val cell = ((y-1)/5*6+(x-1)/5)*7
            pool[cell+3] += (abs(dx)-d).toFloat()
            pool[cell+4] += (abs(dy)-d).toFloat()
            pool[cell + if (dx*dy >= 0) 5 else 6] += d.toFloat()
        }
        if (strong < 12) return null
        for (i in pool.indices) pool[i] =
            if (i%7 < 3) pool[i]/3187.5f - 1f else sqrt(pool[i]/500f)
        val hidden = FloatArray(hiddenSize) { i ->
            maxOf(0f, dot(pool,weights,i*INPUT) + weights[firstBias+i])
        }
        val out = FloatArray(outputSize) { i -> dot(hidden,weights,second+i*hiddenSize) + weights[secondBias+i] }
        val length = sqrt(dot(out,out))
        if (!length.isFinite() || length < 1e-6f) return null
        for (i in out.indices) out[i] /= length
        return out
    }
}
