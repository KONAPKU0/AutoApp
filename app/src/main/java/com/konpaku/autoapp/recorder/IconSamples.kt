package com.konpaku.autoapp.recorder

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.konpaku.autoapp.data.Game
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step
import com.konpaku.autoapp.data.Store
import kotlin.math.abs

/** Keep the original coarse timeline separate from the local pre-touch color map. */
internal fun captureSample(time: Long, jpeg: ByteArray, game: Game, detailed: Boolean): CapturedFrame? {
    val opts = BitmapFactory.Options().apply { inSampleSize = if (detailed) 8 else 32 }
    val bitmap = BitmapFactory.decodeByteArray(jpeg,0,jpeg.size,opts) ?: return null
    return try {
        val width=bitmap.width
        val height=bitmap.height
        if (abs(width*opts.inSampleSize-game.width)>=opts.inSampleSize ||
            abs(height*opts.inSampleSize-game.height)>=opts.inSampleSize) return null
        val pixels=IntArray(width*height)
        bitmap.getPixels(pixels,0,width,0,0,width,height)
        if (!detailed) return CapturedFrame(time,jpeg,pixels)
        val w=(game.width+31)/32
        val h=(game.height+31)/32
        val small=IntArray(w*h) { i ->
            pixels[minOf(height-1,i/w*4+2)*width+minOf(width-1,i%w*4+2)]
        }
        CapturedFrame(time,jpeg,small,TouchMap(width,height,pixels))
    } finally { bitmap.recycle() }
}

/**
 * Store references to existing compressed frames. There are no new screenshot files and no
 * bitmap work on the input thread. The small window is drained at every DOWN, before the game
 * receives a touch. Only the selected witnesses of completed taps survive for offline analysis.
 */
internal class IconSamples(
    private val windowBytes: Int = 5 * 1024 * 1024,
    private val historyBytes: Int = 16 * 1024 * 1024,
) {
    private val recent = ArrayDeque<CapturedFrame>()
    private val history = linkedMapOf<Int, List<CapturedFrame>>()
    private var buffered = 0
    private var retained = 0
    private val CapturedFrame.bytes get() = jpeg.size + pixels.size * Int.SIZE_BYTES + (map?.bytes ?: 0)

    fun offer(frame: CapturedFrame) {
        val last = recent.lastOrNull()
        if (last != null) {
            if (frame.time <= last.time) return
            // Do not reach back through a navigation, stalled capture or a screen change.
            if (frame.time - last.time > 900L || !sameScene(last.pixels, frame.pixels) ||
                (last.map!=null && frame.map!=null && !last.map.sameLight(frame.map))) clearWindow()
            else if (frame.time - last.time < 120L) return
        }
        recent.addLast(frame)
        buffered += frame.bytes
        while (recent.isNotEmpty() && (buffered > windowBytes || frame.time - recent.first().time > WINDOW_MS))
            buffered -= recent.removeFirst().bytes
    }

    private fun candidates(source: CapturedFrame) = recent.filter {
        source.time - it.time in 80L..WINDOW_MS && sameScene(it.pixels, source.pixels)
    }

    /** Preview the exact sample pool for a tap now. Do not consume it, or count the source itself. */
    fun status(source: CapturedFrame): SampleStatus {
        val candidates = candidates(source)
        val choices = if (source.map==null) candidates else candidates
            .filter { it.map?.fingerprint != source.map.fingerprint }.distinctBy { it.map?.fingerprint }
        return SampleStatus(minOf(MAX_SAMPLES, choices.size), choices.any { prior ->
            // Ignore small decoder/lighting noise; the full icon check still decides the mask.
            source.pixels.indices.any { i ->
                val a = source.pixels[i]
                val b = prior.pixels[i]
                abs((a and 255) - (b and 255)) + abs((a shr 8 and 255) - (b shr 8 and 255)) +
                    abs((a shr 16 and 255) - (b shr 16 and 255)) > 84
            }
        })
    }

    fun drain(source: CapturedFrame?, x:Int = -1, y:Int = -1): List<CapturedFrame> {
        val choices = if (source == null) emptyList() else candidates(source)
        clearWindow()
        if (source?.map != null && x>=0 && y>=0)
            return diverseFrames(source,choices,x/8,y/8,MAX_SAMPLES)
        if (choices.size <= MAX_SAMPLES) return choices.asReversed()
        // Cover the whole time range, rather than just the four latest frames.
        return List(MAX_SAMPLES) { i -> choices[choices.lastIndex - i * choices.lastIndex / (MAX_SAMPLES - 1)] }
    }

    fun keep(index: Int, frames: List<CapturedFrame>) {
        if (frames.isEmpty()) return
        history.put(index, frames)?.let { retained -= it.sumOf { frame -> frame.bytes } }
        retained += frames.sumOf { it.bytes }
        while (history.isNotEmpty() && (retained > historyBytes || history.size > 80)) take(history.keys.first())
    }

    fun take(index: Int): List<CapturedFrame> =
        history.remove(index)?.also { list -> retained -= list.sumOf { it.bytes } }.orEmpty()

    fun clearWindow() {
        recent.clear()
        buffered = 0
    }

    fun clear() {
        clearWindow()
        history.clear()
        retained = 0
    }

    companion object {
        private const val WINDOW_MS = 3_000L
        private const val MAX_SAMPLES = 4

        // This check only excludes obvious scene changes. The matcher validates the icon locally.
        fun sameScene(a: IntArray, b: IntArray): Boolean {
            if (a.size != b.size || a.isEmpty()) return false
            var changed = 0
            for (i in a.indices) {
                val difference = abs((a[i] and 255) - (b[i] and 255)) +
                    abs((a[i] shr 8 and 255) - (b[i] shr 8 and 255)) +
                    abs((a[i] shr 16 and 255) - (b[i] shr 16 and 255))
                if (difference > 84 && ++changed * 100 > a.size * 36) return false
            }
            return true
        }
    }
}

internal data class SampleStatus(val count: Int, val variation: Boolean) {
    val label: String get() = when {
        count == 0 -> "等待不同画面 · 重复帧不计"
        count < 2 && variation -> "画面有变化，可稍等再点"
        count < 2 -> "已采 1 张 · 停留可补采"
        variation -> "同页候选 $count 张 · 点击时筛选"
        else -> "同页候选 $count 张 · 变化较小"
    }
}

private fun Bitmap.thumbnail(): IntArray {
    val scaled = Bitmap.createScaledBitmap(this, 40, 24, true)
    return try {
        IntArray(40 * 24).also { scaled.getPixels(it, 0, 40, 0, 0, 40, 24) }
    } finally { if (scaled !== this) scaled.recycle() }
}

/** Decode only while building a template and always release native bitmap storage. */
internal inline fun <T> withIconSamples(
    game: Game, frames: List<CapturedFrame>, source: Bitmap,
    previous: Step? = null, script: Script? = null, store: Store? = null,
    inspect: (List<Bitmap>) -> T,
): T {
    val samples = mutableListOf<Bitmap>()
    // Limit full-size decode memory for high-resolution games.
    val limit = (20L * 1024 * 1024 / (game.width.toLong() * game.height * 4)).coerceIn(0, 4).toInt()
    try {
        for (frame in frames.take(limit)) {
            val bitmap = BitmapFactory.decodeByteArray(frame.jpeg, 0, frame.jpeg.size) ?: continue
            if (bitmap.width == game.width && bitmap.height == game.height &&
                !bitmap.sameAs(source) && samples.none { it.sameAs(bitmap) }) samples += bitmap
            else bitmap.recycle()
        }
        // An evicted tap or a fresh reanalysis can reuse the preceding action's keyframes.
        // Never use the current tap's *result* frames as evidence of the original target.
        if (samples.isEmpty() && previous != null && store != null && script != null && limit > 0) {
            val baseline = source.thumbnail()
            for (name in previous.frames.asReversed().take(limit)) {
                if (manualResult(name)) continue
                val other = BitmapFactory.decodeFile(store.file(script, name).path) ?: continue
                if (other.width == game.width && other.height == game.height &&
                    IconSamples.sameScene(baseline, other.thumbnail()) && !other.sameAs(source) &&
                    samples.none { it.sameAs(other) }) samples += other
                else other.recycle()
            }
        }
        return inspect(samples)
    } finally { samples.forEach { it.recycle() } }
}
