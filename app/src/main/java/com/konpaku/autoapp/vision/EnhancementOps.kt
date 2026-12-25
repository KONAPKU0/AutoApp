package com.konpaku.autoapp.vision

import android.graphics.Rect
import com.konpaku.autoapp.data.Binarize
import com.konpaku.autoapp.data.Enhancement
import com.konpaku.autoapp.data.MaskGrid
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfDouble
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.roundToInt

/** Keep local enlargement bounded even when a script requests it on the entire display. */
internal fun Enhancement.scaleFor(src: Mat): Int {
    var factor = scale
    while (factor > 1 && src.total() * factor * factor > 1_500_000) factor--
    return factor
}

/** Mutates a private BGR work buffer. Polarity is measured after thresholding and inversion. */
internal fun Mat.enhance(p: Enhancement, scale: Int, ink: Boolean? = p.darkInk): Boolean? {
    if (scale > 1) Imgproc.resize(this,this,Size(),scale.toDouble(),scale.toDouble(),Imgproc.INTER_CUBIC)
    if (p.denoise) Imgproc.medianBlur(this,this,3)
    val rgb = p.color
    if (rgb != null) {
        val red = (rgb ushr 16) and 255
        val green = (rgb ushr 8) and 255
        val blue = rgb and 255
        fun range(offset: Int) = Scalar((blue + offset).toDouble(),(green + offset).toDouble(),(red + offset).toDouble())
        Mat().scoped { chosen ->
            Core.inRange(this,range(-p.tolerance),range(p.tolerance),chosen)
            chosen.copyTo(this)
        }
    } else if (p.gray || p.clahe || p.binary != Binarize.NONE || p.stroke != 0) {
        Imgproc.cvtColor(this,this,Imgproc.COLOR_BGR2GRAY)
    }
    if (p.contrast != 100) {
        val slope = p.contrast / 100.0
        convertTo(this,-1,slope,127.5 * (1-slope))
    }
    if (p.clahe) {
        val grid = Imgproc.createCLAHE(2.5,Size(4.0,4.0))
        try { grid.apply(this,this) } finally { grid.collectGarbage() }
    }
    if (p.sharpen) Mat().scoped { blur ->
        Imgproc.GaussianBlur(this,blur,Size(3.0,3.0),1.0)
        Core.addWeighted(this,1.7,blur,-.7,0.0,this)
    }
    when (p.binary) {
        Binarize.NONE -> Unit
        Binarize.FIXED -> Imgproc.threshold(this,this,p.threshold.toDouble(),255.0,Imgproc.THRESH_BINARY)
        Binarize.OTSU -> Imgproc.threshold(this,this,0.0,255.0,Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU)
        Binarize.LOCAL -> Imgproc.adaptiveThreshold(this,this,255.0,Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
            Imgproc.THRESH_BINARY,15,4.0)
    }
    if (p.invert) Core.bitwise_not(this,this)
    if (p.stroke == 0) return null
    val dark = ink ?: (Core.mean(this).`val`[0] >= 127.5)
    val width = kotlin.math.abs(p.stroke)*2.0 + 1.0
    Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE,Size(width,width)).scoped { kernel ->
        if ((p.stroke > 0) == dark) Imgproc.erode(this,this,kernel)
        else Imgproc.dilate(this,this,kernel)
    }
    return dark
}

/** Exclude deactivated buttons even when a grayscale transform preserved their outlines. */
internal fun chroma(image: Mat, mask: Mat): Double = Mat().scoped { g ->
    Mat().scoped { channel ->
        Core.extractChannel(image,g,1)
        Core.extractChannel(image,channel,0)
        val a = Core.norm(channel,g,Core.NORM_L1,mask)
        Core.extractChannel(image,channel,2)
        a + Core.norm(channel,g,Core.NORM_L1,mask)
    }
}

private fun createMask(value: String, ref: Mat, output: Mat) {
    if (value.isEmpty()) return
    val grid = MaskGrid.decode(value)
    val pixels = ByteArray(MaskGrid.WIDTH * MaskGrid.HEIGHT) { if (grid.masked(it)) 0 else -1 }
    Mat(MaskGrid.HEIGHT,MaskGrid.WIDTH,CvType.CV_8UC1).scoped { cells ->
        cells.put(0,0,pixels)
        Imgproc.resize(cells,output,ref.size(),0.0,0.0,Imgproc.INTER_NEAREST)
    }
}

/** Image-only presets. The source BGR pixels are still checked after template localization. */
internal fun Mat.iconFilter(p: Enhancement) {
    if ((p.iconGray || p.edges) && channels() == 3) Imgproc.cvtColor(this, this, Imgproc.COLOR_BGR2GRAY)
    if (p.iconContrast) convertTo(this, -1, 1.35, -44.625)
    if (p.edges) Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0)).scoped { kernel ->
        Imgproc.morphologyEx(this, this, Imgproc.MORPH_GRADIENT, kernel)
    }
}

/** OpenCV treats 8-bit masks as binary. Float weights retain interior details, damp mixed
 * border pixels next to the background, and never reactivate an excluded pixel. */
private fun correlationWeights(ref: Mat, mask: Mat, out: Mat) {
    Mat().scoped { gradient ->
        if (ref.channels() == 3) Imgproc.cvtColor(ref, gradient, Imgproc.COLOR_BGR2GRAY) else ref.copyTo(gradient)
        Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0)).scoped { kernel ->
            Imgproc.morphologyEx(gradient, gradient, Imgproc.MORPH_GRADIENT, kernel)
        }
        Imgproc.threshold(gradient, gradient, 72.0, 72.0, Imgproc.THRESH_TRUNC)
        gradient.convertTo(out, CvType.CV_32F, .52 / 72.0, .48)
    }
    if (!mask.empty()) Mat().scoped { support ->
        mask.convertTo(support, CvType.CV_32F, 1.0 / 255.0)
        Core.multiply(out, support, out)
        Imgproc.blur(support, support, Size(3.0, 3.0))
        Core.multiply(out, support, out)
    }
}

/** Only the offline inspector requests the unmodified spatial response, before rival suppression. */
internal typealias ResponseObserver = (Mat, Int, Int, Int) -> Unit

private fun uniformPatch(area: Mat, mask: Mat? = null): Boolean =
    MatOfDouble().scoped { mean -> MatOfDouble().scoped { std ->
        if (mask == null) Core.meanStdDev(area,mean,std) else Core.meanStdDev(area,mean,std,mask)
        std.toArray().all { it.isFinite() && it <= .001 }
    } }

private fun findPeak(area: Mat, ref: Mat, mask: Mat, scale: Int, weighted: Boolean,
                     negativeProbe: Boolean, probe: TemplateEvidence?, observer: ResponseObserver?): Label? {
    MatOfDouble().scoped { mean -> MatOfDouble().scoped { std ->
        Core.meanStdDev(ref,mean,std,mask)
        if (std.toArray().none { it >= 4.0 }) return null
    } }
    return Mat().scoped { scores ->
        if (weighted) Mat().scoped { weights ->
            correlationWeights(ref, mask, weights)
            Imgproc.matchTemplate(area, ref, scores, Imgproc.TM_CCOEFF_NORMED, weights)
        } else Imgproc.matchTemplate(area,ref,scores,Imgproc.TM_CCOEFF_NORMED,mask)
        if (negativeProbe) {
            // A missing/undefined peak cannot prove the target has gone away. The caller
            // only probes a bounded local icon ROI. Inspect before clamping masked scores.
            if (scores.total() !in 1L..(192L*192)) return null
            val raw = FloatArray(scores.total().toInt())
            scores.get(0,0,raw)
            if (raw.all { !it.isFinite() } && uniformPatch(area))
                return Label("",Rect(0,0,ref.cols(),ref.rows()),0f)
            for ((i, score) in raw.withIndex()) {
                if (score.isFinite() && score in -1.0005f..1.0005f) continue
                val x = i % scores.cols()
                val y = i / scores.cols()
                // Correlation on a flat patch is undefined. Require independent proof
                // of an actually uniform patch before treating that location as absent.
                area.submat(y,y+ref.rows(),x,x+ref.cols()).scoped { part ->
                    if (!uniformPatch(part,mask)) return null
                }
                scores.put(y,x,floatArrayOf(-1f))
            }
        }
        if (weighted || !mask.empty()) {
            // Masked correlation on a flat candidate can return infinities and NaNs.
            Core.patchNaNs(scores,-1.0)
            Imgproc.threshold(scores,scores,1.0005,0.0,Imgproc.THRESH_TOZERO_INV)
        }
        // Masked CCOEFF on a flat patch can also yield a finite, high score. Only
        // discard an apparent rival if its pixels have independently proven flat.
        fun strongest(minimum: Double): Core.MinMaxLocResult? {
            repeat(8) {
                val value = Core.minMaxLoc(scores)
                if (value.maxVal < minimum || !weighted && mask.empty()) return value
                val x = value.maxLoc.x.toInt()
                val y = value.maxLoc.y.toInt()
                val flat = area.submat(y,y+ref.rows(),x,x+ref.cols()).scoped { uniformPatch(it,mask) }
                if (!flat) return value
                scores.put(y,x,floatArrayOf(-1f))
            }
            probe?.conflict()
            return null
        }
        val peak = strongest(.50) ?: return null
        if (!peak.maxVal.isFinite()) return null
        if (probe != null && peak.maxVal <= -1.0 && (weighted || !mask.empty())) {
            if (uniformPatch(area)) probe.observe(0.0,-1.0,.05)
            return null
        }
        val x = peak.maxLoc.x.toInt()
        val y = peak.maxLoc.y.toInt()
        val dx = if (weighted) minOf(8 * scale, maxOf(1,ref.cols()/5)) else maxOf(1,ref.cols()/2)
        val dy = if (weighted) minOf(8 * scale, maxOf(1,ref.rows()/5)) else maxOf(1,ref.rows()/2)
        observer?.invoke(scores, scale, dx, dy)
        scores.submat(maxOf(0,y-dy),minOf(scores.rows(),y+dy+1),
            maxOf(0,x-dx),minOf(scores.cols(),x+dx+1)).scoped { it.setTo(Scalar(-1.0)) }
        val margin = if (weighted) .055 else .05
        val second = strongest(maxOf(.50,peak.maxVal-margin))?.maxVal ?: return null
        probe?.observe(peak.maxVal,second,margin)
        if (second >= .50 && peak.maxVal - second < margin) return null
        val left = (x.toFloat()/scale).roundToInt()
        val top = (y.toFloat()/scale).roundToInt()
        Label("", Rect(left,top,left + ref.cols()/scale,top + ref.rows()/scale),peak.maxVal.toFloat(),
            if (weighted) second.toFloat().coerceIn(-1f, 1f) else -1f)
    }
}

internal fun enhancedMatch(area: Mat, ref: Mat, p: Enhancement, negativeProbe: Boolean = false,
                           probe: TemplateEvidence? = null,
                           observer: ResponseObserver? = null): Label? = Mat().scoped { mask ->
    createMask(p.mask,ref,mask)
    val count = if (mask.empty()) ref.total().toInt() else Core.countNonZero(mask)
    if (count < 16 || 5L*count < ref.total()) return null
    val best = (if (!p.filtersActive && !p.iconGray && !p.iconContrast && !p.edges)
        findPeak(area,ref,mask,1,p.weighted,negativeProbe,probe,observer) else {
        // Scale both sides by the same factor. Keep originals for colour verification below.
        val scale = p.scaleFor(area)
        ref.clone().scoped { template ->
            val ink = template.enhance(p,scale)
            template.iconFilter(p)
            area.clone().scoped { candidate ->
                candidate.enhance(p,scale,ink)
                candidate.iconFilter(p)
                Mat().scoped { scaledMask ->
                    if (!mask.empty()) Imgproc.resize(mask,scaledMask,template.size(),0.0,0.0,Imgproc.INTER_NEAREST)
                    findPeak(candidate,template,scaledMask,scale,p.weighted,negativeProbe,probe,observer)
                }
            }
        }
    }) ?: return null
    // Never let the colour penalty turn a strong, possibly disabled icon into a negative.
    if (negativeProbe) return best
    val box = best.box
    area.submat(box.top,box.bottom,box.left,box.right).scoped { patch ->
        val colorError = Core.norm(patch,ref,Core.NORM_L1,mask) / (count*3.0*255.0)
        val original = chroma(ref,mask)
        if (original >= count*24.0 && chroma(patch,mask) < original*.4) return null
        best.copy(score = (best.score-colorError).toFloat().coerceIn(0f,1f))
    }
}
