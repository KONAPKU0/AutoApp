package com.konpaku.autoapp.recorder

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.konpaku.autoapp.data.Enhancement
import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Region
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step
import com.konpaku.autoapp.data.TimeoutAction
import com.konpaku.autoapp.data.Store
import com.konpaku.autoapp.engine.isTap
import com.konpaku.autoapp.engine.Safety
import com.konpaku.autoapp.engine.isLoadingLabel
import com.konpaku.autoapp.engine.resultMarker
import com.konpaku.autoapp.vision.Label
import com.konpaku.autoapp.vision.Vision
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Capture real loading gaps before any choice reduces the next step's lead-in delay. */
internal fun Script.withRecordedTimeouts(): Script = copy(steps = steps.mapIndexed { i, step ->
    val next = steps.getOrNull(i + 1)
    if (step.kind != Kind.TAP || next == null || !OutcomeExtractor.follows(step,next)) step
    else step.copy(timeoutMs=maxOf(step.timeoutMs,next.delayMs.coerceIn(0,1_800_000L)*2))
})

class Analyzer(private val vision: Vision, private val store: Store, private val autoMask: Boolean = true) {
    /** The original recording and captures stay immutable. Only the generated steps are returned. */
    suspend fun analyze(raw: Script): Script = process(raw, optimizeTargets = true)

    internal suspend fun analyze(raw: Script, samples: IconSamples?): Script = try {
        process(raw, optimizeTargets = true, samples = samples)
    } finally { samples?.clear() }

    /** Preserve edited targets, timeouts, verification overrides and all raw recordings. */
    suspend fun inferOutcomes(script: Script): Script = process(script, optimizeTargets = false)

    private suspend fun process(raw: Script, optimizeTargets: Boolean, samples: IconSamples? = null): Script = withContext(Dispatchers.IO) {
        val results = OutcomeExtractor(raw, store, vision, autoMask)
        raw.copy(steps = raw.steps.mapIndexed { index, step ->
            ensureActive()
            if (!step.enabled) return@mapIndexed step
            val witnesses = samples?.take(index).orEmpty()
            if (samples != null && step.kind.isTap()) {
                store.reviewSamples.remember(raw, step, witnesses.map { it.jpeg })
            }
            val canOptimize = optimizeTargets && !step.manual && step.onTimeout == TimeoutAction.INHERIT
            // Reanalysis may upgrade a generated 2.2 icon, never a hand-picked or edited rule.
            val upgrade = autoMask && step.kind == Kind.TAP_IMAGE && step.imageGroup == null && step.image.startsWith("target-") &&
                step.enhance == Enhancement() && step.text.isEmpty() && step.reviewHint == null
            val needsTarget = canOptimize && (step.kind == Kind.TAP || upgrade)
            val infer = step.kind.isTap() && step.verifyResult &&
                step.resultMarker(raw.steps.getOrNull(index + 1)) == null
            if (step.before.isBlank() || (!needsTarget && !infer)) return@mapIndexed step
            val frame = BitmapFactory.decodeFile(store.file(raw, step.before).path) ?: return@mapIndexed step
            try {
                if (frame.width != raw.game.width || frame.height != raw.game.height) return@mapIndexed step
                val labels = results.labels(step.before, frame)
                val target = if (needsTarget) optimize(raw, index, step, frame, labels, witnesses, samples==null) else step
                if (!infer) return@mapIndexed target
                ensureActive()
                val result = results.find(index, frame, labels) ?: return@mapIndexed if (
                    canOptimize && target.reviewHint == null && results.suggestedRegions > 0
                ) target.copy(reviewHint = com.konpaku.autoapp.data.ReviewHint(
                    "有 ${results.suggestedRegions} 处稳定变化。请在「怎样算成功」中点「对比前后变化」选择完成标志。",
                    source = com.konpaku.autoapp.data.ReviewSource.RECORDING_END
                )) else target
                // A slow response is reflected by the gap *after* this tap, before the next one.
                // Only raise timeouts when generating a script, never while filling an edited one.
                val gap = raw.steps.getOrNull(index + 1)
                    ?.takeIf { canOptimize && OutcomeExtractor.follows(step, it) }?.delayMs ?: 0L
                target.copy(outcome = result, timeoutMs = maxOf(target.timeoutMs, gap.coerceIn(0L, 1_800_000L) * 2))
            } finally {
                frame.recycle()
            }
        })
    }

    private fun optimize(raw: Script, index: Int, step: Step, frame: Bitmap, labels: List<Label>,
                         witnesses: List<CapturedFrame>, reanalyzing:Boolean): Step {
        val w = frame.width
        val h = frame.height
        val x = step.x
        val y = step.y
        val halfW = max(w / 7, 140)
        val halfH = max(h / 7, 96)
        val region = Region(max(0, x - halfW), max(0, y - halfH), minOf(w, x + halfW), minOf(h, y + halfH))
        val near = Rect(x - 18, y - 16, x + 18, y + 16)
        val label = labels
            .filter { it.score >= .76f && it.text.isNotBlank() && '|' !in it.text && Rect.intersects(it.box, near) }
            .minByOrNull {
                val dx = it.box.centerX() - x
                val dy = it.box.centerY() - y
                dx * dx + dy * dy
            }
        val upgrade = step.kind == Kind.TAP_IMAGE
        val text = if (upgrade) "" else label?.text.orEmpty()
        val threshold = if (upgrade) step.threshold else .88f
        val previous = raw.steps.getOrNull(index - 1)?.takeIf { autoMask && OutcomeExtractor.follows(it, step) }
        val canMask = autoMask && !Safety.screenWarning(labels.map { it.text }) && labels.none { isLoadingLabel(it.text) }
        if (upgrade && !canMask) return step
        val candidate = withIconSamples(raw.game, if (canMask) witnesses else emptyList(), frame,
            previous.takeIf { canMask && reanalyzing }, raw, store) { samples ->
            vision.recordedIcon(raw.game, step, frame, samples, canMask, if (upgrade) step.region else region,
                threshold, requireProfile = upgrade)
        }
        if (upgrade && (candidate == null || !candidate.enhance.imageActive)) return step
        val image = candidate?.template?.let { bytes ->
            // Indexes are not asset identities. Never overwrite the prior revision's crop.
            "target-${java.util.UUID.randomUUID()}.png".also { store.snapshot(raw, it, bytes) }
        }.orEmpty()
        if (upgrade) return step.copy(image = image, templateBox = candidate?.box, enhance = requireNotNull(candidate).enhance)
        if (image.isEmpty() && text.isBlank()) return step.copy(name = "点击画面 ${index + 1}")
        return step.copy(
            name = if (text.isBlank()) "点击图标 ${index + 1}" else "点击「$text」",
            kind = if (text.isBlank()) Kind.TAP_IMAGE else Kind.TAP_TEXT,
            text = text, image = image, region = region, threshold = threshold,
            textAnchor = label?.box?.takeIf { it.contains(x,y) && it.left >= 0 && it.top >= 0 &&
                it.right <= w && it.bottom <= h }?.let { Region(it.left,it.top,it.right,it.bottom) },
            templateBox = candidate?.box, enhance = candidate?.enhance ?: Enhancement(),
            delayMs = minOf(step.delayMs, 300),
            timeoutMs = maxOf(step.timeoutMs, if (index == 0) 120_000L else 15_000L, step.delayMs * 2).coerceAtMost(3_600_000),
        )
    }
}
