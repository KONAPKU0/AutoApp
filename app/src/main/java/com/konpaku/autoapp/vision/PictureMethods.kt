package com.konpaku.autoapp.vision

import com.konpaku.autoapp.data.Enhancement
import com.konpaku.autoapp.data.PictureMethod
import org.opencv.core.*
import org.opencv.features2d.*
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.roundToInt

/** Descriptors propose a translation. The original colour pixels still have to match uniquely. */
private fun aligned(area: Mat, ref: Mat, settings: Enhancement, method: PictureMethod, probe: TemplateEvidence?): Label? {
    if (minOf(ref.width(), ref.height()) < 40 || area.total() > 900_000) return null
    val detector: Feature2D = if (method == PictureMethod.ORB)
        ORB.create(360, 1.2f, 4, 7, 0, 2, ORB.HARRIS_SCORE, 15, 10)
        else AKAZE.create().also { it.setThreshold(.0006) }
    val matcher = DescriptorMatcher.create(DescriptorMatcher.BRUTEFORCE_HAMMING)
    val points = MatOfKeyPoint()
    val scene = MatOfKeyPoint()
    val vectors = Mat()
    val observed = Mat()
    val mask = Mat()
    val gray = Mat()
    val pairs = mutableListOf<MatOfDMatch>()
    try {
        Imgproc.cvtColor(ref,gray,Imgproc.COLOR_BGR2GRAY)
        detector.detectAndCompute(gray,mask,points,vectors)
        if (vectors.rows() !in 7..1400) return null
        Imgproc.cvtColor(area,gray,Imgproc.COLOR_BGR2GRAY)
        detector.detectAndCompute(gray,mask,scene,observed)
        if (observed.rows() !in 7..3000) return null
        matcher.knnMatch(vectors,observed,pairs,2)
        val a = points.toArray()
        val b = scene.toArray()
        val offsets = pairs.mapNotNull {
            val matches = it.toArray()
            matches.firstOrNull()?.takeIf { m -> matches.size >= 2 && m.distance < matches[1].distance * .74f }
        }.distinctBy { it.trainIdx }.map {
            val u = a[it.queryIdx].pt
            val v = b[it.trainIdx].pt
            Point(v.x - u.x, v.y - u.y)
        }
        if (offsets.size < 6) return null
        val x = offsets.map { it.x }.sorted()[offsets.size / 2]
        val y = offsets.map { it.y }.sorted()[offsets.size / 2]
        val votes = offsets.count { abs(it.x-x) <= 3 && abs(it.y-y) <= 3 }
        if (votes < 6 || votes * 3 < offsets.size * 2) return null
        return enhancedMatch(area,ref,settings,probe=probe)?.takeIf { abs(it.box.left-x) <= 3 && abs(it.box.top-y) <= 3 }
    } finally {
        pairs.forEach { it.release() }
        listOf(points,scene,vectors,observed,mask,gray).forEach { it.release() }
        detector.clear()
        matcher.clear()
    }
}

private fun scaled(area: Mat, ref: Mat, p: Enhancement, threshold: Float, probe: TemplateEvidence?): Label? {
    if (ref.total() > 160_000 || area.total() > 1_100_000) return null
    var best: Label? = null
    for (percent in intArrayOf(100,95,105,90,110,85,115)) {
        val w = (ref.width() * percent / 100f).roundToInt()
        val h = (ref.height() * percent / 100f).roundToInt()
        if (w !in 12..area.width() || h !in 8..area.height()) continue
        val match = if (percent == 100) enhancedMatch(area,ref,p,probe=probe) else Mat().scoped { resized ->
            Imgproc.resize(ref,resized,Size(w.toDouble(),h.toDouble()),0.0,0.0,Imgproc.INTER_LINEAR)
            enhancedMatch(area,resized,p,probe=probe)
        }
        if (match == null || !match.score.isFinite()) continue
        val old = best
        if (old != null && old.score >= threshold && match.score >= threshold &&
            (abs(old.box.centerX()-match.box.centerX()) > 4 || abs(old.box.centerY()-match.box.centerY()) > 4)) {
            probe?.conflict()
            return null
        }
        if (old == null || match.score > old.score) best = match
    }
    return best
}

internal fun rankedMatch(area: Mat, ref: Mat, p: Enhancement, threshold: Float, probe: TemplateEvidence? = null): Label? {
    fun run(method: PictureMethod) = when (method) {
        PictureMethod.TEMPLATE -> enhancedMatch(area,ref,p,probe=probe)
        PictureMethod.SCALE -> scaled(area,ref,p,threshold,probe)
        else -> aligned(area,ref,p,method,probe)
    }
    val hit = run(p.method)
    if (p.fallback == null || p.method == p.fallback || hit != null && hit.score >= threshold) return hit
    return run(p.fallback)?.takeIf { it.score > (hit?.score ?: 0f) } ?: hit
}
