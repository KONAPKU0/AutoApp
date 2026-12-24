package com.konpaku.autoapp.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.isTap
import com.konpaku.autoapp.engine.sameIconPage
import com.konpaku.autoapp.recorder.OutcomeExtractor
import com.konpaku.autoapp.recorder.resultFrames
import com.konpaku.autoapp.vision.*
import kotlinx.coroutines.*
import java.io.File
import kotlin.math.abs

internal data class MaskReport(
    val settings: Enhancement, val region: Region?, val threshold: Float,
    val method: String, val scores: List<Float>, val original: List<Float>,
) {
    fun describes(rule: RecognitionRule) = rule.region == region && rule.threshold == threshold &&
        rule.enhance == settings
}

internal val Enhancement.manualMask get() = mask.isNotBlank() && (!weighted || autoMaskDisabled)
internal fun RecognitionRule.shouldMask(enabled: Boolean) = enabled && activeImage.isNotBlank() &&
    !enhance.autoMaskDisabled && !enhance.manualMask

/** The switch controls future attempts as well as the profile already saved on this step. */
internal fun RecognitionRule.allowsMask(global: Boolean) = shouldMask(global || enhance.weighted)

/** Never use a tap's result as positive evidence for its own target, or borrow across a splice. */
internal fun Script.templateFrames(index: Int, result: Boolean): List<String> {
    val step = steps[index]
    if (result) return resultFrames(this, index).map { it.first }.filter { it != step.before }
    val previous = steps.getOrNull(index - 1)
    val contiguous = previous != null && previous.enabled && previous.kind.isTap() && !previous.breakAfter &&
        (OutcomeExtractor.follows(previous, step) || (step.before.isEmpty() && !step.kind.isTap()))
    return buildList {
        if (step.before.isNotBlank()) add(step.before)
        if (contiguous) addAll(resultFrames(this@templateFrames, index - 1).map { it.first })
    }.distinct()
}

private fun File.decode(game: Game): Bitmap? {
    if (!isFile) return null
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, opts)
    if (opts.outWidth != game.width || opts.outHeight != game.height) return null
    opts.inJustDecodeBounds = false
    return BitmapFactory.decodeFile(path, opts)
}

private fun Region.rect() = Rect(left, top, right, bottom)

/** Only bind an older crop to a frame if that frame really contains the saved pixels. */
private fun Vision.originalBox(frame: Bitmap, template: Bitmap, rule: RecognitionRule): Region? {
    val found = rule.imageBox ?: match(frame, template, rule.region?.rect())?.let {
        Region(it.box.left, it.box.top, it.box.right, it.box.bottom)
    } ?: return null
    if (found.left < 0 || found.top < 0 || found.right > frame.width || found.bottom > frame.height ||
        found.right - found.left != template.width || found.bottom - found.top != template.height) return null
    val tile = Bitmap.createBitmap(frame, found.left, found.top, template.width, template.height)
    return try { found.takeIf { tile.sameAs(template) } } finally { if (tile !== frame) tile.recycle() }
}

/** Analyze in memory. The optional source image from the crop workbench stays owned by its caller. */
internal suspend fun RecognitionRule.analyzeTemplate(
    host: AutoApp, script: Script, index: Int, result: Boolean, generate: Boolean,
    source: Bitmap? = null, captured: SampleSource? = null, compare: Boolean = false,
): RecognitionRule = withContext(Dispatchers.Default) {
    val step = script.steps[index]
    val roi = region ?: Region(0, 0, script.game.width, script.game.height)
    val loaded = mutableListOf<Bitmap>()
    try {
        val template = requireNotNull(crop?.bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            ?: BitmapFactory.decodeFile(host.store.file(script, image).path)) { "无法读取图片模板" }
        loaded += template
        val files = script.templateFrames(index, result).map { host.store.file(script, it) }
        val originals = mutableListOf<Bitmap>()
        if (source != null) originals += source
        if (result && captured?.bytes != null && source == null) {
            val extra = captured.load(host, script)
            loaded += extra
            originals += extra
        }
        val runtime = if (!result && step.kind.isTap() && step.image.isNotEmpty())
            host.store.iconSamples(script, step) else emptyList()
        // Bound decoded input memory independently from the number of recorded screenshots.
        val capacity = (28_000_000L / (script.game.width.toLong() * script.game.height * 4)).toInt().coerceIn(1, 6)
        if (!result && image.isNotBlank()) {
            val learned = crop?.learnedSource?.takeIf { it.isNotEmpty() } ?:
                host.store.reviewSamples.forStep(script,step.copy(before = "learned-" + image))
            for (bytes in learned) {
                if (originals.size >= capacity) break
                val frame = BitmapFactory.decodeByteArray(bytes,0,bytes.size) ?: continue
                loaded += frame
                originals += frame
            }
        }
        val candidates = (files.take(1) + runtime).distinct()
        for (file in candidates) {
            ensureActive()
            if (originals.size >= capacity) break
            val frame = file.decode(script.game) ?: continue
            loaded += frame
            originals += frame
        }
        if (!result) for (bytes in host.store.reviewSamples.forStep(script,step)) {
            if (originals.size >= capacity) break
            val witness = BitmapFactory.decodeByteArray(bytes,0,bytes.size) ?: continue
            loaded += witness
            originals += witness
        }
        for (file in files.drop(1).distinct()) {
            if (originals.size >= capacity) break
            val extra = file.decode(script.game) ?: continue
            loaded += extra
            originals += extra
        }
        val (frame, box) = requireNotNull(originals.firstNotNullOfOrNull { candidate ->
            host.vision.originalBox(candidate, template, this@analyzeTemplate)?.let { candidate to it }
        }) { "找不到模板对应的原始画面，请切换画面重新框选" }
        val samples = originals.filter { it !== frame && !frame.sameAs(it) && sameIconPage(frame, it, box) }
        val report = if (compare) {
            require(samples.isNotEmpty()) { "缺少不同的同页样本，请先录制或用真实画面校准" }
            val profile = requireNotNull(host.vision.compareMethods(frame,template,box.rect(),roi.rect(),
                samples,enhance,threshold,true)) { "没有算法在全部样本中定位正确，已保留原设置" }
            MaskReport(profile.settings,region,threshold,profile.method,profile.scores,profile.originalScores)
        } else if (generate) {
            val profile = requireNotNull(host.vision.optimizeIcon(frame, box, samples, roi,
                enhance.withoutAutoMask().copy(autoMaskDisabled = false), threshold)) {
                "无法生成可靠蒙版，请换一张同页截图或手动调整"
            }
            check(profile.unique && profile.scores.firstOrNull()?.let { it >= threshold } == true) {
                "目标不唯一或分数过低，已保留原规则"
            }
            val proof = requireNotNull(host.vision.matchEnhanced(frame, template, roi.rect(), profile.settings))
            check(proof.score >= threshold && abs(proof.box.left - box.left) <= 3 && abs(proof.box.top - box.top) <= 3) {
                "蒙版改变了匹配位置，已保留原规则"
            }
            if (result) {
                val before = requireNotNull(step.before.takeIf { it.isNotBlank() }?.let {
                    host.store.file(script, it).decode(script.game)
                }) { "缺少操作前画面，无法排除误判，保留原完成条件" }
                loaded += before
                val negative = host.vision.matchEnhanced(before, template, roi.rect(), profile.settings)
                check((negative?.score ?: 0f) < minOf(.65f, threshold)) { "操作前也可能命中，已保留原完成条件" }
            }
            MaskReport(profile.settings, region, threshold, profile.method, profile.scores, profile.originalScores)
        } else {
            val all = listOf(frame) + samples
            val raw = all.map { host.vision.match(it, template, roi.rect())?.score ?: 0f }
            val processed = if (enhance.imageActive) all.map {
                host.vision.matchEnhanced(it, template, roi.rect(), enhance)?.score ?: 0f
            } else raw
            MaskReport(enhance, region, threshold, "当前模板", processed, raw)
        }
        copy(enhance = report.settings, maskReport = report)
    } finally {
        loaded.forEach { it.recycle() }
    }
}

/** Failure to find a safe mask must not prevent a user from keeping a valid raw crop. */
internal suspend fun RecognitionRule.withAutomaticMask(
    host: AutoApp, script: Script, index: Int, result: Boolean, frame: Bitmap,
): RecognitionRule {
    if (!shouldMask(host.assistant.options.mask)) return this
    return try { analyzeTemplate(host, script, index, result, true, source = frame) }
    catch (e: CancellationException) { throw e }
    catch (_: Exception) { this }
}
