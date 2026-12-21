package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.Rect
import com.konpaku.autoapp.data.ImageGroup
import com.konpaku.autoapp.vision.IconEmbedding
import com.konpaku.autoapp.vision.IconSimilarity
import com.konpaku.autoapp.vision.Vision

/** Owned by one matcher (one script revision). A vector can veto, never locate, an input. */
internal class VisualCheck(private val vision: Vision) {
    private val vectors = linkedMapOf<String,FloatArray>()
    fun check(frame: Bitmap, box: Rect, name: String, group: ImageGroup?,
              bitmap: Bitmap? = null, load: (String) -> Bitmap): IconSimilarity? {
        val model = vision.embedding ?: return null
        val current = model.encode(frame,box) ?: return null
        fun vector(path: String): FloatArray? {
            vectors[path]?.let { return it }
            val origin = if (path == name && bitmap != null) bitmap else load(path)
            val vector = try { model.encode(origin) } finally { if (origin !== bitmap) origin.recycle() }
                ?: return null
            if (vectors.size >= 128) vectors.remove(vectors.keys.first())
            vectors[path] = vector
            return vector
        }
        val yes = (listOf(name) + group?.extra.orEmpty()).mapNotNull(::vector)
        val no = group?.negative.orEmpty().mapNotNull(::vector)
        return IconEmbedding.compare(current,yes,no)
    }
}
