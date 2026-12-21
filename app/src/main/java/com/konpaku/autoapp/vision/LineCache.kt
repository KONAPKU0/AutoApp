package com.konpaku.autoapp.vision

/**
 * A single player's small read-through cache of immutable pixel copies. The full text detector
 * and screen safety checks still run on every frame. An inference is reusable only when both
 * input dimensions and every BGR byte of a newly detected line match, never from OCR text alone.
 */
internal class LineCache(private val budget: Int = 512 * 1024) {
    private data class Key(val x: Int,val y: Int,val w: Int,val h: Int)
    private data class Entry(val bytes: ByteArray, val result: Pair<String,Float>)
    private val lines = LinkedHashMap<Key,Entry>(64,.75f,true)
    // Each player reads one line at a time. Reuse only a comparison buffer,
    // never the bytes held by a cache entry. Failed reads cannot poison an entry.
    private var comparison: ByteArray? = null
    var used = 0
        private set
    val size get() = lines.size
    fun clear() {
        lines.clear()
        comparison = null
        used = 0
    }

    fun recognize(
        x: Int,y: Int,w: Int,h: Int, read: (ByteArray) -> Boolean,
        infer: () -> Pair<String,Float>
    ): Pair<String,Float> {
        if (w !in 1..4096 || h !in 1..4096) return infer()
        val n = w*h*3
        if (n > minOf(96*1024,budget)) return infer()
        val pixels = comparison?.takeIf { it.size == n }?.apply { fill(0) } ?: ByteArray(n)
        comparison = null
        if (!read(pixels)) return infer()
        val key = Key(x,y,w,h)
        val prior = lines[key]
        if (prior != null && prior.bytes.contentEquals(pixels)) {
            comparison = pixels
            return prior.result
        }
        val result = infer()
        if (prior != null) {
            used -= requireNotNull(lines.remove(key)).bytes.size
            comparison = prior.bytes
        }
        while (used+n > budget || lines.size >= 64) {
            val iterator = lines.entries.iterator()
            used -= iterator.next().value.bytes.size
            iterator.remove()
        }
        used += n
        lines[key] = Entry(pixels,result)
        return result
    }
}
