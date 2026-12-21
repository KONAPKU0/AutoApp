package com.konpaku.autoapp.vision

import android.graphics.Bitmap
import android.graphics.Rect
import com.konpaku.autoapp.data.Enhancement
import com.konpaku.autoapp.data.PictureMethod
import kotlin.math.abs

internal data class Trial(val method: PictureMethod, val hits: List<Float>, val ns: Long) {
    val passed get() = hits.count { it > 0f }
    val complete get() = hits.isNotEmpty() && passed == hits.size
}

internal fun List<Trial>.ranked() = filter { it.complete }.sortedBy { it.ns }

/** Compare actual locations, not raw confidence scales across algorithms. A single
 * source cannot qualify a method. Fresh frames are always checked again during replay. */
internal fun Vision.compareMethods(frame: Bitmap, template: Bitmap, expected: Rect, region: Rect,
    samples: List<Bitmap>, settings: Enhancement, threshold: Float, exhaustive: Boolean): IconProfile? {
    if (samples.isEmpty() || region.width() * region.height().toLong() > 1_100_000) return null
    val frames = listOf(frame) + samples.take(4)
    val trials = mutableListOf<Trial>()
    val methods = if (exhaustive) PictureMethod.entries else listOf(PictureMethod.TEMPLATE,PictureMethod.SCALE,
        PictureMethod.ORB,PictureMethod.AKAZE)
    for (method in methods) {
        val choice = settings.copy(method = method, fallback = null)
        val start = System.nanoTime()
        val scores = frames.mapIndexed { i, f ->
            val hit = matchEnhanced(f,template,region,choice,threshold)
            val error = if (i == 0) 2 else 6
            if (hit == null || !hit.score.isFinite() || hit.score < threshold ||
                abs(hit.box.centerX()-expected.centerX()) > error ||
                abs(hit.box.centerY()-expected.centerY()) > error) 0f else hit.score
        }
        val trial = Trial(method,scores,System.nanoTime()-start)
        trials += trial
        if (!exhaustive && trial.complete && scores.min() > .97f) break
    }
    val ranking = trials.ranked()
    val winner = ranking.firstOrNull() ?: return null
    val backup = ranking.getOrNull(1)?.method
    val summary = trials.joinToString("\n") {
        "${it.method.title}  ${it.passed}/${frames.size}  平均 ${it.ns / frames.size / 100_000 / 10.0} ms"
    }
    return IconProfile(settings.copy(method = winner.method, fallback = backup), winner.hits,
        trials.first().hits,true,summary)
}
