package com.konpaku.autoapp.data

import java.util.Base64
import kotlinx.serialization.Serializable

@Serializable
enum class Binarize { NONE, FIXED, OTSU, LOCAL }

@Serializable
enum class PictureMethod(val title: String) {
    TEMPLATE("模板"), ORB("ORB"), AKAZE("AKAZE"), SCALE("多尺度")
}

/** Each target owns its own settings. Mask coordinates are relative to the template. */
@Serializable
data class Enhancement(
    val scale: Int = 1,
    val gray: Boolean = false,
    val contrast: Int = 100,
    val clahe: Boolean = false,
    val denoise: Boolean = false,
    val sharpen: Boolean = false,
    val invert: Boolean = false,
    val binary: Binarize = Binarize.NONE,
    val threshold: Int = 128,
    val stroke: Int = 0,
    val darkInk: Boolean? = null,
    val color: Int? = null,
    val tolerance: Int = 45,
    val mask: String = "",
    // These template-only options must not alter text recognition on an OCR + picture fallback.
    val weighted: Boolean = false,
    val edges: Boolean = false,
    val iconGray: Boolean = false,
    val iconContrast: Boolean = false,
    val autoMaskDisabled: Boolean = false,
    val method: PictureMethod = PictureMethod.TEMPLATE,
    val fallback: PictureMethod? = null,
) {
    init {
        require(scale in 1..4 && contrast in 50..250 && threshold in 0..255 &&
            stroke in -2..2 && tolerance in 1..150) { "图像增强参数无效" }
        if (mask.isNotEmpty()) require(MaskGrid.decode(mask).usable) { "模板遮罩覆盖过多" }
    }

    val filtersActive: Boolean get() = scale != 1 || gray || contrast != 100 || clahe || denoise ||
        sharpen || invert || binary != Binarize.NONE || stroke != 0 || color != null

    val imageActive get() = filtersActive || mask.isNotEmpty() || weighted || edges || iconGray || iconContrast ||
        method != PictureMethod.TEMPLATE || fallback != null

    fun withoutAutoMask() = copy(mask = "", weighted = false, edges = false, iconGray = false, iconContrast = false,
        method = PictureMethod.TEMPLATE, fallback = null)
}

/** A bounded, immutable one-bit mask. Set cells are excluded from picture matching. */
internal class MaskGrid private constructor(private val bits: ByteArray) {
    companion object {
        const val WIDTH = 128
        const val HEIGHT = 64
        private const val SIZE = WIDTH * HEIGHT
        private const val BYTES = SIZE / 8
        val empty = MaskGrid(ByteArray(BYTES))

        internal fun excluding(cells: BooleanArray): MaskGrid {
            require(cells.size == SIZE)
            val bits = ByteArray(BYTES)
            for (i in cells.indices) if (cells[i]) bits.setBit(i, false)
            return MaskGrid(bits)
        }

        fun decode(value: String): MaskGrid {
            if (value.isEmpty()) return empty
            require(value.length == (BYTES + 2) / 3 * 4) { "遮罩数据长度无效" }
            val bytes = Base64.getDecoder().decode(value)
            require(bytes.size == BYTES) { "遮罩数据无效" }
            return MaskGrid(bytes)
        }

        private fun ByteArray.setBit(at: Int, erase: Boolean) {
            val byte = at / 8
            val flag = 1 shl (at % 8)
            this[byte] = (if (erase) this[byte].toInt() and flag.inv()
                else this[byte].toInt() or flag).toByte()
        }

        /** Compare co-located samples. Reject page changes and isolated compression noise. */
        fun changes(reference: IntArray, frames: List<IntArray>): MaskGrid {
            require(reference.size == SIZE)
            val seen = BooleanArray(SIZE)
            for (other in frames.take(5)) {
                if (other.size != SIZE) continue
                val delta = BooleanArray(SIZE)
                var count = 0
                for (i in reference.indices) {
                    val a = reference[i]
                    val b = other[i]
                    val diff = kotlin.math.abs((a and 255) - (b and 255)) +
                        kotlin.math.abs(((a ushr 8) and 255) - ((b ushr 8) and 255)) +
                        kotlin.math.abs(((a ushr 16) and 255) - ((b ushr 16) and 255))
                    if (diff >= 105) {
                        delta[i] = true
                        count++
                    }
                }
                if (count !in 4..SIZE / 3) continue
                for (i in delta.indices) if (delta[i]) {
                    val x = i % WIDTH
                    val y = i / WIDTH
                    var neighbours = 0
                    for (row in maxOf(0,y-1)..minOf(HEIGHT-1,y+1))
                        for (col in maxOf(0,x-1)..minOf(WIDTH-1,x+1))
                            if (delta[row*WIDTH+col]) neighbours++
                    if (neighbours >= 3) seen[i] = true
                }
            }
            val result = ByteArray(BYTES)
            for (i in seen.indices) if (seen[i]) {
                val x = i % WIDTH
                val y = i / WIDTH
                for (row in maxOf(0,y-1)..minOf(HEIGHT-1,y+1))
                    for (col in maxOf(0,x-1)..minOf(WIDTH-1,x+1))
                        result.setBit(row*WIDTH+col, false)
            }
            return MaskGrid(result).takeIf { it.covered <= SIZE / 2 } ?: empty
        }
    }

    val covered = bits.sumOf { (it.toInt() and 255).countOneBits() }
    val percent get() = covered * 100 / SIZE
    val usable get() = covered <= SIZE * 3 / 4

    fun encode(): String = if (covered == 0) "" else Base64.getEncoder().encodeToString(bits)

    fun masked(index: Int): Boolean =
        bits[index / 8].toInt() and (1 shl (index % 8)) != 0

    fun union(other: MaskGrid) = MaskGrid(ByteArray(BYTES) {
        (bits[it].toInt() or other.bits[it].toInt()).toByte()
    })

    fun rectangle(x0: Float, y0: Float, x1: Float, y1: Float): MaskGrid {
        val next = bits.copyOf()
        val left = (minOf(x0,x1)*WIDTH).toInt().coerceIn(0,WIDTH-1)
        val right = kotlin.math.ceil(maxOf(x0,x1)*WIDTH).toInt().coerceIn(left+1,WIDTH)
        val top = (minOf(y0,y1)*HEIGHT).toInt().coerceIn(0,HEIGHT-1)
        val bottom = kotlin.math.ceil(maxOf(y0,y1)*HEIGHT).toInt().coerceIn(top+1,HEIGHT)
        for (row in top until bottom) for (col in left until right)
            next.setBit(row*WIDTH+col, false)
        return MaskGrid(next)
    }

    /** Normalized endpoints and radius in fractions of image height. */
    fun brush(x0: Float, y0: Float, x1: Float, y1: Float, radius: Float, aspect: Float, erase: Boolean): MaskGrid {
        val next = bits.copyOf()
        val dx = x1-x0
        val dy = y1-y0
        val distance = maxOf(kotlin.math.abs(dx*WIDTH), kotlin.math.abs(dy*HEIGHT))
        val steps = kotlin.math.ceil(distance).toInt().coerceIn(1,WIDTH)
        val ry = maxOf(1f, radius*HEIGHT)
        val rx = maxOf(1f, radius*WIDTH/aspect.coerceAtLeast(.01f))
        for (i in 0..steps) {
            val cx = (x0 + dx*i/steps)*WIDTH
            val cy = (y0 + dy*i/steps)*HEIGHT
            for (y in (cy-ry).toInt().coerceAtLeast(0)..(cy+ry).toInt().coerceAtMost(HEIGHT-1)) {
                for (x in (cx-rx).toInt().coerceAtLeast(0)..(cx+rx).toInt().coerceAtMost(WIDTH-1)) {
                    val a = (x+.5f-cx)/rx
                    val b = (y+.5f-cy)/ry
                    if (a*a+b*b <= 1f) next.setBit(y*WIDTH+x,erase)
                }
            }
        }
        return MaskGrid(next)
    }
}
