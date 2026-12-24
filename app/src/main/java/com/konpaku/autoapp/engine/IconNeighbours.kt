package com.konpaku.autoapp.engine

import android.graphics.BitmapFactory
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.vision.IconEmbedding
import com.konpaku.autoapp.vision.SearchVector
import com.konpaku.autoapp.vision.Vision
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.roundToInt

/** Per-simulation index. Its scores are a review aid only. Never share vectors between games. */
internal suspend fun Script.neighbours(positions:List<StepAddress>, store:Store,
                                       network:IconEmbedding?,vision:Vision?=null):Map<StepAddress,String> {
    val model = network ?: return emptyMap()
    val targets = positions.filter {
        val step = it.step(this)
        step.kind in setOf(Kind.TAP_IMAGE,Kind.TAP_TEXT,Kind.WAIT_IMAGE) && step.image.isNotBlank()
    }
    if (targets.size < 2) return emptyMap()
    val vectors = linkedMapOf<String,SearchVector?>()
    for (path in targets.asSequence().map { it.step(this).image }.distinct().take(256)) {
        currentCoroutineContext().ensureActive()
        vectors[path] = runCatching {
            val file = store.file(this,path)
            if (file.length() !in 1..4_194_304L) return@runCatching null
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path,size)
            if (size.outWidth !in 8..2048 || size.outHeight !in 8..2048 ||
                size.outWidth*size.outHeight>600_000) return@runCatching null
            val bitmap = BitmapFactory.decodeFile(file.path) ?: return@runCatching null
            try {
                model.encode(bitmap)?.let { vision?.searchDescriptor(bitmap,it) ?: SearchVector(it,null) }
            } finally { bitmap.recycle() }
        }.getOrNull()
    }
    val grouped = targets.groupBy { it.step(this).image }
    val notes = mutableMapOf<StepAddress,String>()
    for ((path,query) in vectors) {
        currentCoroutineContext().ensureActive()
        if (query == null) continue
        val scores = vectors.mapNotNull { (name,candidate) ->
            if (candidate==null) return@mapNotNull null
            val score = query.similarity(candidate) ?: return@mapNotNull null
            if (score<.80f) null else name to score
        }.sortedByDescending { it.second }
        for (source in grouped.getValue(path)) {
            val items=scores.asSequence().mapNotNull { (name,score) ->
                grouped.getValue(name).firstOrNull { it!=source }?.let {
                    it.label(this@neighbours)+" "+(score*100).roundToInt()+"%"
                }
            }.take(3).toList()
            if (items.isNotEmpty()) notes[source]="相似模板 · "+items.joinToString("、")+
                "。相似度仅供比较。若对应不同按钮，请限定范围或增加文字锚点。"
        }
    }
    return notes
}
