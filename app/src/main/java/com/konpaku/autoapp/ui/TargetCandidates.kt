package com.konpaku.autoapp.ui

import android.graphics.Bitmap
import android.graphics.Rect
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.ai.Suggestions
import com.konpaku.autoapp.ai.compactLabel
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.*
import com.konpaku.autoapp.vision.Label
import com.konpaku.autoapp.vision.ocrPresets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.abs

internal data class TargetOption(val title: String, val rule: RecognitionRule, val test: FrameInspection)
internal data class TargetComparison(val original: FrameInspection, val options: List<TargetOption>)

/** Generated waits often have no frame of their own. Use the same evidence as offline review. */
internal fun targetSource(script: Script, index: Int): SampleSource? {
    val step = script.steps[index]
    if (step.before.isNotBlank()) return SampleSource("操作前", step.before)
    if (step.kind != Kind.WAIT_TEXT && step.kind != Kind.WAIT_IMAGE) return null
    val previous = script.steps.getOrNull(index - 1) ?: return null
    return if (previous.enabled && !previous.breakAfter && previous.kind.isTap() && previous.after.isNotBlank())
        SampleSource("上一步结果", previous.after) else null
}

/** The trial rule is a single target. Don't let an old image fallback rescue a failed OCR candidate. */
internal fun RecognitionRule.wordOptions(
    raw: String, box: Region, area: Region, settings: Enhancement, tap: Boolean,
): List<RecognitionRule> {
    val word = Suggestions.gameLabel(raw)
    if (word.isBlank() || word.none(Char::isLetter) || isLoadingLabel(word) || Safety.approval(word)) return emptyList()
    val rule = RecognitionRule(MatchMode.TEXT, word, "", area, threshold, x = x, y = y,
        originalText = word, textBox = box, enhance = settings.withoutAutoMask().copy(autoMaskDisabled = false))
    return buildList {
        if (tap) compactLabel(word)?.let { add(rule.copy(text = it, fuzzy = true)) }
        add(rule)
    }
}

private fun Game.around(x: Int, y: Int, width: Int, height: Int): Region {
    val w = minOf(this.width, width)
    val h = minOf(this.height, height)
    val left = (x - w / 2).coerceIn(0, this.width - w)
    val top = (y - h / 2).coerceIn(0, this.height - h)
    return Region(left, top, left + w, top + h)
}

/** Only reads the provided screenshot and templates. New images stay in the editor draft until Save. */
internal suspend fun compareTargets(
    host: AutoApp, script: Script, index: Int, target: RecognitionRule, frame: Bitmap,
): TargetComparison = withContext(Dispatchers.Default) {
    val step = script.steps[index]
    val tap = step.kind.isTap()
    require(tap || step.kind == Kind.WAIT_TEXT || step.kind == Kind.WAIT_IMAGE)
    val game = script.game
    val labels = FrameMatcher(script, host.store, host.vision, scripted = true).read(frame)
    check(labels.none { isLoadingLabel(it.text) }) { "画面仍在加载，请换一张页面已就绪的截图" }
    suspend fun trial(rule: RecognitionRule, original: Boolean = false): FrameInspection {
        val draft = rule.applyTarget(step)
        val inputs = rule.draftImages
        // An alternate appearance on a wait must not be mistaken for the new candidate.
        return inspectFrame(host, script, if (original) draft else draft.copy(alternate = null, variants = emptyList()),
            frame, result = false, drafts = inputs, checkedLabels = labels)
    }
    val current = trial(target, original = true)
    // The selected rule can always be tested. Automatic alternatives still use the
    // stricter suggestion policy and must not silently retarget a confirmation.
    if (Safety.blocked(step.text) || Safety.approval(step.text) ||
        Safety.screenWarning(labels.map { it.text }) || labels.any { Safety.approval(it.text) }) {
        return@withContext TargetComparison(current, emptyList())
    }
    val anchor = (if (target.mode.pixels) target.imageBox else target.textBox)
        ?: current.box?.takeIf { current.success && !tap }
    val cx = anchor?.let { (it.left + it.right) / 2 } ?: if (tap) target.x
        else target.region?.let { (it.left + it.right) / 2 }
    val cy = anchor?.let { (it.top + it.bottom) / 2 } ?: if (tap) target.y
        else target.region?.let { (it.top + it.bottom) / 2 }
    val area = if (cx != null && cy != null) game.around(cx, cy, 288, 112) else null
    val options = mutableListOf<TargetOption>()
    suspend fun offer(rule: RecognitionRule, title: String, box: Region) {
        ensureActive()
        val test = trial(rule)
        val hit = test.box ?: return
        if (!test.success || abs(box.left - hit.left) > 3 || abs(box.top - hit.top) > 3) return
        if (tap && (test.x != target.x || test.y != target.y)) return
        options += TargetOption(title, rule, test)
    }
    suspend fun words(source: List<Label>, settings: Enhancement, preset: String) {
        if (step.alternate != null) return // WAIT_TEXT cannot keep a WAIT_IMAGE alternate.
        val nearby = source.filter { line ->
            line.score >= .7f && (area == null || with(line.box) {
                centerX() in area.left until area.right && centerY() in area.top until area.bottom &&
                    (!tap || (requireNotNull(cx) in left - 14 until right + 14 &&
                        requireNotNull(cy) in top - 14 until bottom + 14))
            })
        }.sortedByDescending { it.score }
        for (line in nearby.take(if (tap) 2 else 5)) {
            val box = with(line.box) { Region(left, top, right, bottom) }
            val search = if (settings.filtersActive) requireNotNull(area) else box.padded(game)
            for (rule in target.wordOptions(line.text, box, search, settings, tap)) {
                if (options.any { it.rule.text == rule.text && it.rule.fuzzy == rule.fuzzy }) continue
                val matching = if (rule.fuzzy) "包含" else "整行"
                offer(rule, "$preset · $matching「${rule.text}」", box)
            }
        }
    }
    words(labels, Enhancement(), "原图")
    if (area != null) {
        val roi = Rect(area.left, area.top, area.right, area.bottom)
        for ((preset, settings) in ocrPresets.drop(1)) {
            ensureActive()
            if (options.size >= 4 || step.alternate != null) break
            words(host.vision.readEnhanced(frame, roi, settings), settings, preset)
        }
        val box = anchor ?: game.around(requireNotNull(cx), requireNotNull(cy), 112, 64)
        val image = try {
            validateCrop(host, script, step, frame, box, result = false)
        } catch (_: IllegalArgumentException) { null }
        if (image != null) {
            val settings = if (box == target.imageBox) target.enhance
                else Enhancement(autoMaskDisabled = target.enhance.autoMaskDisabled)
            val raw = RecognitionRule(MatchMode.IMAGE, "", image.name, image.region, maxOf(target.threshold, .90f),
                x = target.x, y = target.y, imageBox = box, crop = image, enhance = settings)
            val rule = raw.withAutomaticMask(host, script, index, false, frame)
            val title = when {
                rule.maskReport != null -> "图片模板 · ${rule.maskReport.method}"
                settings.mask.isNotEmpty() -> "模板 · 沿用原遮罩"
                else -> "重新提取图片模板"
            }
            offer(rule, title, box)
        }
    }
    TargetComparison(current, options)
}
