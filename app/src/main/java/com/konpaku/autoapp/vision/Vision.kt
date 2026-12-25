package com.konpaku.autoapp.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import com.konpaku.autoapp.ADAPTIVE_POLL
import com.konpaku.autoapp.data.Enhancement
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfDouble
import org.opencv.core.MatOfPoint
import org.opencv.imgproc.Imgproc
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Coordinates always refer to the unscaled input bitmap; scores range from zero to one. */
data class Label(val text: String, val box: Rect, val score: Float, val secondScore: Float = -1f)

internal inline fun <M : Mat, T> M.scoped(block: (M) -> T): T =
    try { block(this) } finally { release() }

/** Blocking calls. Share an instance between recording and playback on a worker thread. */
class Vision(context: Context) : AutoCloseable {
    private val assets = context.applicationContext.assets
    private val preferences = context.applicationContext.getSharedPreferences("display",Context.MODE_PRIVATE)
    internal val adaptivePoll get() = preferences.getBoolean(ADAPTIVE_POLL,true)
    internal val adaptiveWaitSeconds get() = preferences.getInt(com.konpaku.autoapp.engine.WAIT_SECONDS,
        com.konpaku.autoapp.engine.DEFAULT_WAIT_SECONDS)
    internal val embedding by lazy { IconEmbedding.load(context.applicationContext) }
    internal val retrieval by lazy { IconEmbedding.retrieval(context.applicationContext) }
    private val mobile = lazy { runCatching { MobileFeatures(assets) }.getOrNull() }
    @Synchronized internal fun searchDescriptor(bitmap:Bitmap, small:FloatArray):SearchVector {
        val features=if (closed || !useEmbedding) null else runCatching { mobile.value?.encode(bitmap) }.getOrNull()
        return SearchVector(small,features)
    }
    internal val useEmbedding get() = preferences.getBoolean("iconEmbedding",true)
    private var confidenceBuffer = FloatArray(0)
    private var maskBuffer = ByteArray(0)
    private val decoder by lazy {
        val keys = assets.open("ocr/keys.txt").bufferedReader(Charsets.UTF_8).use { it.readLines() }
        check(keys.size == 18383) { "OCR 字典版本不符" }
        CtcDecoder(keys)
    }
    private val detector = lazy { PaddleModel(assets, detector = true) }
    private val recognizer = lazy { PaddleModel(assets, detector = false) }
    private var closed = false

    private inline fun <T> withImage(bitmap: Bitmap, block: (Mat) -> T): T {
        check(!closed)
        check(openCv) { "OpenCV 加载失败" }
        return Mat().scoped { bgr ->
            Mat().scoped { rgba ->
                Utils.bitmapToMat(bitmap, rgba)
                Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)
            }
            block(bgr)
        }
    }

    fun read(bitmap: Bitmap): List<Label> = readFrame(bitmap,null)

    @Synchronized
    internal fun readFrame(bitmap: Bitmap, cache: LineCache?): List<Label> = withImage(bitmap) { src ->
        readMat(src, cache)
    }

    private fun readMat(src: Mat, cache: LineCache?): List<Label> {
        val regions = detect(src).ifEmpty {
            // A tight single-line crop can be too small for the detector.
            if (src.rows() <= 96 && src.cols() in src.rows()..560)
                listOf(Rect(0, 0, src.cols(), src.rows())) else emptyList()
        }
        return regions.mapNotNull { r ->
            src.submat(r.top, r.bottom, r.left, r.right).scoped { patch ->
                val infer = {
                    val w = ((r.width() * 6f / r.height()).roundToInt() * 8).coerceIn(32, 640)
                    val shape = longArrayOf(1, w / 8L, decoder.classes.toLong())
                    decoder.decode(recognizer.value.run(patch, w, 48, shape))
                }
                val (text, score) = cache?.recognize(r.left,r.top,r.width(),r.height(),{ dst ->
                    // A submatrix generally shares the row stride of its parent.
                    if (patch.isContinuous) patch.get(0,0,dst) == dst.size
                    else patch.clone().scoped { it.get(0,0,dst) == dst.size }
                },infer) ?: infer()
                if (text.isNotBlank() && score >= .50f) Label(text, r, score) else null
            }
        }.sortedWith(compareBy({ it.box.top / 10 }, { it.box.left }))
    }

    /** OCR localizes on the cropped image, so adjacent text outside the box cannot join a line. */
    @Synchronized
    fun readEnhanced(bitmap: Bitmap, region: Rect?, settings: Enhancement): List<Label> {
        val bounds = Rect(0,0,bitmap.width,bitmap.height)
        if (region != null && !bounds.intersect(region)) return emptyList()
        val tile = if (bounds.width()==bitmap.width && bounds.height()==bitmap.height) bitmap
            else Bitmap.createBitmap(bitmap,bounds.left,bounds.top,bounds.width(),bounds.height())
        return try {
            withImage(tile) { src ->
                val scale = settings.scaleFor(src)
                src.enhance(settings,scale)
                if (src.channels() == 1) Imgproc.cvtColor(src,src,Imgproc.COLOR_GRAY2BGR)
                readMat(src,null).map { label ->
                    val r = label.box
                    label.copy(box = Rect(
                        bounds.left + r.left / scale,
                        bounds.top + r.top / scale,
                        bounds.left + (r.right + scale - 1) / scale,
                        bounds.top + (r.bottom + scale - 1) / scale
                    ))
                }
            }
        } finally { if (tile !== bitmap) tile.recycle() }
    }

    /** Caller owns the rendered preview. No frame or template is altered in storage. */
    @Synchronized
    internal fun enhancedPreview(source: Bitmap, settings: Enhancement): Bitmap = withImage(source) { src ->
        src.enhance(settings,settings.scaleFor(src))
        src.iconFilter(settings)
        Imgproc.cvtColor(src,src,if (src.channels()==1) Imgproc.COLOR_GRAY2RGBA else Imgproc.COLOR_BGR2RGBA)
        Bitmap.createBitmap(src.cols(),src.rows(),Bitmap.Config.ARGB_8888).also { Utils.matToBitmap(src,it) }
    }

    /** A preview and actual playback share the same filters and uniqueness checks. */
    fun matchEnhanced(bitmap: Bitmap, template: Bitmap, roi: Rect?, settings: Enhancement, threshold: Float = .90f): Label? =
        enhanced(bitmap,template,roi,settings,threshold,null)

    /** Keep the strongest response before colour penalties for disappearance tests. */
    internal fun inspectTemplate(bitmap: Bitmap, template: Bitmap, roi: Rect?, settings: Enhancement,
                                 threshold: Float, probe: TemplateEvidence): Label? {
        val result = if (settings.imageActive) enhanced(bitmap,template,roi,settings,threshold,probe)
            else plain(bitmap,template,roi,true,probe)
        return result?.takeUnless { probe.disputed }
    }

    @Synchronized
    private fun enhanced(bitmap: Bitmap, template: Bitmap, roi: Rect?, settings: Enhancement,
                         threshold: Float, probe: TemplateEvidence?): Label? {
        val bounds = Rect(0,0,bitmap.width,bitmap.height)
        if (roi != null && !bounds.intersect(roi)) return null
        if (template.width > bounds.width() || template.height > bounds.height()) return null
        val tile = if (bounds.width()==bitmap.width && bounds.height()==bitmap.height) bitmap
            else Bitmap.createBitmap(bitmap,bounds.left,bounds.top,bounds.width(),bounds.height())
        return try {
            withImage(tile) { area ->
                withImage(template) { ref ->
                    rankedMatch(area,ref,settings,threshold,probe)?.also { it.box.offset(bounds.left,bounds.top) }
                }
            }
        } finally { if (tile !== bitmap) tile.recycle() }
    }

    /** Correlation surface of the primary template at native size. No fallback or action. */
    @Synchronized
    internal fun templateHeatmap(bitmap: Bitmap, template: Bitmap, bounds: Rect, settings: Enhancement): Heatmap {
        require(Rect(0,0,bitmap.width,bitmap.height).contains(bounds) &&
            bounds.width() >= template.width && bounds.height() >= template.height) { "搜索范围无法放下模板" }
        require(bounds.width().toLong() * bounds.height() <= 4_200_000) { "请先缩小搜索范围" }
        val tile = Bitmap.createBitmap(bitmap,bounds.left,bounds.top,bounds.width(),bounds.height())
        var heat: Heatmap? = null
        try {
            withImage(tile) { area ->
                withImage(template) { ref ->
                    enhancedMatch(area,ref,settings) { mat, scale, dx, dy ->
                        val scores = FloatArray(mat.total().toInt())
                        mat.get(0,0,scores)
                        heat = Heatmap.fromScores(scores,mat.cols(),scale,dx,dy)
                    }
                }
            }
        } finally { if (tile !== bitmap) tile.recycle() }
        return requireNotNull(heat) { "有效区域太小或缺少可区分的纹理，请调整蒙版或重框模板" }
    }

    /** Used only to disprove an icon on the recorded destination. No coordinates escape. */
    @Synchronized
    internal fun disprovesIcon(
        bitmap: Bitmap, template: Bitmap, roi: Rect, settings: Enhancement, threshold: Float,
    ): Boolean {
        if (!Rect(0,0,bitmap.width,bitmap.height).contains(roi) ||
            roi.width() !in template.width until template.width*2 ||
            roi.height() !in template.height until template.height*2) return false
        val tile = Bitmap.createBitmap(bitmap,roi.left,roi.top,roi.width(),roi.height())
        return try {
            val peak = withImage(tile) { area -> withImage(template) { ref ->
                enhancedMatch(area,ref,settings,negativeProbe=true)
            } } ?: return false
            val limit = threshold - .04f
            peak.score.isFinite() && peak.score < limit && peak.secondScore.isFinite() && peak.secondScore < limit
        } finally { if (tile !== bitmap) tile.recycle() }
    }

    /** A negative example may veto a candidate but can never supply its coordinates. */
    internal fun acceptAppearance(frame: Bitmap, rect: Rect, positive: Bitmap,
                                  negatives: List<String>, load: (String) -> Bitmap): Boolean {
        val crop = Bitmap.createBitmap(frame,rect.left,rect.top,rect.width(),rect.height())
        val actual = Bitmap.createScaledBitmap(crop,positive.width,positive.height,true)
        return try {
            val bounds = Rect(0,0,actual.width,actual.height)
            val yes = match(actual,positive,bounds)?.score ?: return false
            for (name in negatives) {
                val no = load(name)
                try {
                    if (no.width != positive.width || no.height != positive.height) return false
                    val wrong = match(actual,no,bounds)?.score ?: return false
                    if (wrong >= yes - .035f) return false
                } finally { no.recycle() }
            }
            true
        } finally {
            if (actual !== crop) actual.recycle()
            if (crop !== frame) crop.recycle()
        }
    }

    /** DB segmentation returns the inner text area. Expand each box back to the glyph boundary. */
    private fun detect(src: Mat): List<Rect> {
        val scale = min(1.0, 960.0 / max(src.cols(), src.rows()))
        fun align(n: Int) = max(1, (n * scale / 32.0).roundToInt()) * 32
        val w = align(src.cols())
        val h = align(src.rows())
        val sx = src.cols().toFloat() / w
        val sy = src.rows().toFloat() / h
        val shape = longArrayOf(1, 1, h.toLong(), w.toLong())
        if (confidenceBuffer.size != w*h) {
            confidenceBuffer = FloatArray(w*h)
            maskBuffer = ByteArray(w*h)
        }
        val confidence = confidenceBuffer
        detector.value.run(src, w, h, shape).get(confidence)
        val mask = maskBuffer
        for (i in mask.indices) mask[i] = if (confidence[i] > .30f) (-1).toByte() else 0
        val contours = ArrayList<MatOfPoint>()
        try {
            Mat(h, w, CvType.CV_8UC1).scoped { binary ->
                binary.put(0, 0, mask)
                Mat().scoped { info ->
                    Imgproc.findContours(binary, contours, info, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
                }
            }
            return contours.mapNotNull { contour ->
                val b = Imgproc.boundingRect(contour)
                if (b.width < 4 || b.height < 4 || b.height > b.width * 3) return@mapNotNull null
                var sum = 0f
                for (y in b.y until b.y + b.height) {
                    for (x in b.x until b.x + b.width) sum += confidence[y * w + x]
                }
                val area = b.width * b.height
                if (sum / area < .45f) return@mapNotNull null
                val pad = .75f * area / (b.width + b.height)
                val rect = Rect(
                    max(0, ((b.x - pad) * sx).roundToInt()),
                    max(0, ((b.y - pad) * sy).roundToInt()),
                    min(src.cols(), ((b.x + b.width + pad) * sx).roundToInt()),
                    min(src.rows(), ((b.y + b.height + pad) * sy).roundToInt())
                )
                rect to sum
            }.sortedByDescending { it.second }.take(64).map { it.first }
        } finally {
            contours.forEach { it.release() }
        }
    }

    /** Search only where the full template fits in the requested region. */
    fun match(bitmap: Bitmap, template: Bitmap, roi: Rect? = null, checkRivals: Boolean = false): Label? =
        plain(bitmap,template,roi,checkRivals,null)

    @Synchronized
    private fun plain(bitmap: Bitmap, template: Bitmap, roi: Rect?, checkRivals: Boolean, probe: TemplateEvidence?): Label? {
        val bounds = Rect(0, 0, bitmap.width, bitmap.height)
        if (roi != null && !bounds.intersect(roi)) return null
        val w = template.width
        val h = template.height
        if (w > bounds.width() || h > bounds.height()) return null
        return withImage(template) { ref ->
            MatOfDouble().scoped { mean ->
                MatOfDouble().scoped { std ->
                    Core.meanStdDev(ref, mean, std)
                    // TM_CCOEFF_NORMED reports 1 for constant templates at every position.
                    if (std.toArray().all { it < 4.0 }) return null
                }
            }
            // Crop before native conversion: small targets no longer allocate two screen-size Mats.
            val tile = if (bounds.width()==bitmap.width && bounds.height()==bitmap.height) bitmap
                else Bitmap.createBitmap(bitmap,bounds.left,bounds.top,bounds.width(),bounds.height())
            try {
                withImage(tile) { area ->
                    var rival = -1f
                    val peak = Mat().scoped { result ->
                        Imgproc.matchTemplate(area, ref, result, Imgproc.TM_CCOEFF_NORMED)
                        val best = Core.minMaxLoc(result)
                        // Only the local peak belongs to the same icon. Preserve the strongest
                        // competing location for the two-frame motion check, before color penalties.
                        if (checkRivals && best.maxVal.isFinite()) {
                            val x = best.maxLoc.x.toInt()
                            val y = best.maxLoc.y.toInt()
                            val radius = minOf(8, minOf(w,h)/6)
                            result.submat(maxOf(0,y-radius),minOf(result.rows(),y+radius+1),
                                maxOf(0,x-radius),minOf(result.cols(),x+radius+1)).scoped {
                                it.setTo(org.opencv.core.Scalar(-1.0))
                            }
                            rival = Core.minMaxLoc(result).maxVal.toFloat()
                        }
                        best
                    }
                    probe?.observe(peak.maxVal,rival.toDouble(),.05)
                    if (!peak.maxVal.isFinite()) return null
                    val x = peak.maxLoc.x.toInt()
                    val y = peak.maxLoc.y.toInt()
                    // Penalize a button changing color when it becomes disabled.
                    val colorError = area.submat(y, y + h, x, x + w).scoped { patch ->
                        if (probe != null && !probe.absent && !probe.disputed) Mat().scoped { mask ->
                            val original = chroma(ref,mask)
                            if (original >= w.toDouble()*h*24 && chroma(patch,mask) < original*.4) return null
                        }
                        Core.norm(patch, ref, Core.NORM_L1) / (w.toDouble() * h * 3 * 255)
                    }
                    val score = (peak.maxVal - colorError).toFloat().coerceIn(0f, 1f)
                    val rect = Rect(x,y,x+w,y+h).apply { offset(bounds.left,bounds.top) }
                    Label("",rect,score,rival)
                }
            } finally {
                if (tile !== bitmap) tile.recycle()
            }
        }
    }

    /** Only for suggesting repairs. Normal playback always checks the full colour template. */
    @Synchronized
    internal fun uniqueShape(bitmap: Bitmap, template: Bitmap): Label? {
        val w = template.width
        val h = template.height
        if (w !in 10..bitmap.width/2 || h !in 8..bitmap.height/3) return null
        return withImage(template) { ref ->
            Imgproc.cvtColor(ref,ref,Imgproc.COLOR_BGR2GRAY)
            MatOfDouble().scoped { mean -> MatOfDouble().scoped { std ->
                Core.meanStdDev(ref, mean, std)
                if (std.toArray()[0] < 12.0) return null
            } }
            withImage(bitmap) { src ->
                Imgproc.cvtColor(src,src,Imgproc.COLOR_BGR2GRAY)
                Mat().scoped { map ->
                    Imgproc.matchTemplate(src, ref, map, Imgproc.TM_CCOEFF_NORMED)
                    val peak = Core.minMaxLoc(map)
                    if (!peak.maxVal.isFinite() || peak.maxVal < .90) return null
                    val x=peak.maxLoc.x.toInt()
                    val y=peak.maxLoc.y.toInt()
                    map.submat(max(0,y-h/2), min(map.rows(),y+h/2+1),
                        max(0,x-w/2), min(map.cols(),x+w/2+1)).scoped {
                        it.setTo(org.opencv.core.Scalar(-1.0))
                    }
                    val second=Core.minMaxLoc(map).maxVal
                    if (second >= .84 || peak.maxVal-second < .1) return null
                    Label("", Rect(x,y,x+w,y+h),peak.maxVal.toFloat())
                }
            }
        }
    }

    /** Caller owns the returned crop, including when the source is smaller than the target. */
    fun cropTarget(bitmap: Bitmap, x: Int, y: Int): Bitmap {
        val w = min(112, bitmap.width)
        val h = min(64, bitmap.height)
        val left = (x - w / 2).coerceIn(0, bitmap.width - w)
        val top = (y - h / 2).coerceIn(0, bitmap.height - h)
        val crop = Bitmap.createBitmap(bitmap, left, top, w, h)
        return if (crop === bitmap) bitmap.copy(Bitmap.Config.ARGB_8888, false) else crop
    }

    /** Offline device diagnostic. Keys are expected labels; values are actual OCR output. */
    @Synchronized
    fun selfTest(): Map<String, String> {
        val samples = listOf("领取奖励", "領取獎勵", "プレゼント", "REWARDS")
        val image = Bitmap.createBitmap(512, samples.size * 100, Bitmap.Config.ARGB_8888)
        return try {
            val canvas = Canvas(image)
            canvas.drawColor(Color.rgb(24, 34, 46))
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = 48f
                textAlign = Paint.Align.CENTER
                color = Color.WHITE
            }
            samples.forEachIndexed { i, text ->
                canvas.drawText(text, 256f, 66f + i * 100, paint)
            }
            val labels = read(image)
            samples.mapIndexed { i, expected ->
                expected to labels.filter { it.box.centerY() / 100 == i }
                    .sortedBy { it.box.left }.joinToString("") { it.text }
            }.toMap()
        } finally {
            image.recycle()
        }
    }

    /** Release large reusable arrays between games, keeping the read-only model sessions warm. */
    @Synchronized
    internal fun releaseWorkBuffers() {
        confidenceBuffer = FloatArray(0)
        maskBuffer = ByteArray(0)
        if (detector.isInitialized()) detector.value.releaseWorkBuffers()
        if (recognizer.isInitialized()) recognizer.value.releaseWorkBuffers()
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        releaseWorkBuffers()
        if (detector.isInitialized()) detector.value.close()
        if (recognizer.isInitialized()) recognizer.value.close()
        if (mobile.isInitialized()) mobile.value?.close()
    }

    companion object {
        private val openCv by lazy { OpenCVLoader.initLocal() }
    }
}
