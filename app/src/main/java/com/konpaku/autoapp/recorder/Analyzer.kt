package com.konpaku.autoapp.recorder

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Region
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step
import com.konpaku.autoapp.data.TimeoutAction
import com.konpaku.autoapp.data.Store
import com.konpaku.autoapp.engine.isTap
import com.konpaku.autoapp.engine.resultMarker
import com.konpaku.autoapp.vision.Label
import com.konpaku.autoapp.vision.Vision
import java.io.ByteArrayOutputStream
import kotlin.math.abs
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

class Analyzer(private val vision: Vision, private val store: Store) {
    /** The original recording and captures stay immutable. Only the generated steps are returned. */
    suspend fun analyze(raw: Script): Script = process(raw, optimizeTargets = true)

    /** Preserve edited targets, timeouts, verification overrides and all raw recordings. */
    suspend fun inferOutcomes(script: Script): Script = process(script, optimizeTargets = false)

    private suspend fun process(raw: Script, optimizeTargets: Boolean): Script = withContext(Dispatchers.IO) {
        val results = OutcomeExtractor(raw, store, vision)
        raw.copy(steps = raw.steps.mapIndexed { index, step ->
            ensureActive()
            if (!step.enabled) return@mapIndexed step
            val canOptimize = optimizeTargets && !step.manual && step.onTimeout == TimeoutAction.INHERIT
            val needsTarget = canOptimize && step.kind == Kind.TAP
            val infer = step.kind.isTap() && step.verifyResult &&
                step.resultMarker(raw.steps.getOrNull(index + 1)) == null
            if (step.before.isBlank() || (!needsTarget && !infer)) return@mapIndexed step
            val frame = BitmapFactory.decodeFile(store.file(raw, step.before).path) ?: return@mapIndexed step
            try {
                if (frame.width != raw.game.width || frame.height != raw.game.height) return@mapIndexed step
                val labels = results.labels(step.before, frame)
                val target = if (needsTarget) optimize(raw, index, step, frame, labels) else step
                if (!infer) return@mapIndexed target
                ensureActive()
                val result = results.find(index, frame, labels) ?: return@mapIndexed target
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

    private fun optimize(raw: Script, index: Int, step: Step, frame: Bitmap, labels: List<Label>): Step {
        val w = frame.width
        val h = frame.height
        val x = step.x
        val y = step.y
        val halfW = max(w / 7, 140)
        val halfH = max(h / 7, 96)
        val region = Region(max(0, x - halfW), max(0, y - halfH), minOf(w, x + halfW), minOf(h, y + halfH))
        val roi = Rect(region.left, region.top, region.right, region.bottom)
        val near = Rect(x - 18, y - 16, x + 18, y + 16)
        val label = labels
            .filter { it.score >= .76f && it.text.isNotBlank() && '|' !in it.text && Rect.intersects(it.box, near) }
            .minByOrNull {
                val dx = it.box.centerX() - x
                val dy = it.box.centerY() - y
                dx * dx + dy * dy
            }
        val text = label?.text.orEmpty()
        val crop = vision.cropTarget(frame, x, y)
        val image = try {
            // Self-match catches solid backgrounds and repeated icons that would select a neighbour.
            val match = vision.match(frame, crop, roi)
            val left = (x - crop.width / 2).coerceIn(0, w - crop.width)
            val top = (y - crop.height / 2).coerceIn(0, h - crop.height)
            if (match == null || match.score < .88f || abs(match.box.left - left) > 4 ||
                abs(match.box.top - top) > 4) "" else {
                // Indexes are not asset identities. Reordered or copied steps can still use older crops.
                val bytes = ByteArrayOutputStream()
                check(crop.compress(Bitmap.CompressFormat.PNG, 100, bytes))
                val id = java.util.UUID.randomUUID()
                "target-$id.png".also { store.snapshot(raw, it, bytes.toByteArray()) }
            }
        } finally {
            if (crop !== frame) crop.recycle()
        }
        if (image.isEmpty() && text.isBlank()) return step.copy(name = "点击画面 ${index + 1}")
        return step.copy(
            name = if (text.isBlank()) "点击图标 ${index + 1}" else "点击「$text」",
            kind = if (text.isBlank()) Kind.TAP_IMAGE else Kind.TAP_TEXT,
            text = text, image = image, region = region, threshold = .88f,
            delayMs = minOf(step.delayMs, 300),
            timeoutMs = maxOf(step.timeoutMs, if (index == 0) 120_000L else 15_000L, step.delayMs * 2).coerceAtMost(3_600_000),
        )
    }
}
