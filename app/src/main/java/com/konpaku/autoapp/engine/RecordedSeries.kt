package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.recorder.RecordingChange
import com.konpaku.autoapp.recorder.RecordingPlan
import com.konpaku.autoapp.recorder.RecordingProposal

internal enum class LoopIntent(val title: String) {
    CLAIM("领取并返回"), NAVIGATE("重复导航"), UNKNOWN("意图不明确"), RISK("可能涉及敏感操作")
}

// Deliberately exclude single-row states such as "已领取". These are exact alternatives.
internal const val ALL_CLAIMED = "已全部领取|已全部領取|全部已领取|全部已領取|すべて受取済み|全て受取済み|All claimed|All collected"
internal const val NONE_AVAILABLE = "暂无可领取奖励|暫無可領取獎勵|没有可领取的奖励|沒有可領取的獎勵|受け取れる報酬はありません|No rewards available"
private const val CLAIM = "领取|領取|领取奖励|領取獎勵|受取|受け取る|受け取り|Claim|Collect|Claim rewards"
private const val RETURN = "关闭|關閉|返回|戻る|閉じる|Close|Back|点击空白处关闭|點擊空白處關閉"
private val spending = Regex("体力|體力|扫荡|掃蕩|有料|スタミナ|消耗|抽取|抽奖|抽獎|消費|兑换|兌換|spend|stamina|buy|pay|purchase|sweep")
private fun String.safeLabel() = !Safety.blocked(this) && !Safety.approval(this) &&
    !Safety.screenWarning(listOf(this)) && !spending.containsMatchIn(normalized(this))

// Only approved button names reach the cloud. Never include names, screenshot paths or results.
internal fun Step.loopWord(): String? = when {
    matchesText(text, CLAIM) -> "claim"
    matchesText(text, RETURN) -> "return"
    navigationTarget() -> normalized(text)
    else -> null
}

private data class Signal(val action: String, val result: String)

private fun Step.signal(): Signal? {
    if (kind != Kind.TAP_TEXT || !enabled || breakAfter || reviewHint != null || lostJump ||
        onTimeout !in setOf(TimeoutAction.INHERIT, TimeoutAction.PAUSE) ||
        !verifyResult || before.isBlank() || after.isBlank() || before == after || region == null ||
        x !in region.left until region.right || y !in region.top until region.bottom ||
        otherwiseText.isNotEmpty() || otherwiseImage.isNotEmpty() || !name.safeLabel() ||
        yes.isNotEmpty() || no.isNotEmpty() || !text.safeLabel()) return null
    val label = outcome?.text ?: return null
    if (label.isBlank() || '|' in label || isLoadingLabel(label) || !label.safeLabel() ||
        normalized(label) == normalized(text)) return null
    return Signal(loopWord() ?: return null, normalized(label))
}

private fun intent(body: List<Signal>): LoopIntent? {
    if (body.distinctBy { it.action }.size < 2) return null // repeated taps may mean the UI stalled
    if (body.none { it.action == "claim" }) return LoopIntent.NAVIGATE
    return LoopIntent.CLAIM.takeIf {
        body.first().action == "claim" && body.last().action == "return" &&
            body.count { it.action == "claim" } == 1
    }
}

internal class RecordedSeries(
    private val source: Script, val start: Int, val width: Int, val rounds: Int, val goal: LoopIntent
) {
    val body = source.steps.subList(start, start + rounds * width)

    fun applyTo(current: Script, limit: Int, exit: String): Script {
        require(limit in 2..rounds)
        val children = body.take(limit * width).map {
            // An image crop is not an OCR bounding box. Do not apply its offset to text hits.
            it.copy(onTimeout = TimeoutAction.PAUSE, allowRetry = false, fuzzy = false, image = "",
                templateBox = if (it.image.isEmpty()) it.templateBox else null)
        }
        val loop = Step("${goal.title} · 最多 ${limit} 轮", Kind.LOOP, yes = children,
            demonstratedWidth = width, otherwiseText = exit, onTimeout = TimeoutAction.PAUSE)
        val change = RecordingProposal(start, RecordingChange.LOOP, loop.name, "", listOf(loop), body.size)
        return RecordingPlan(source, listOf(change), emptyList(), "").applyTo(current, setOf(0))
    }
}

/** Compare actions and outcomes, not coordinates, timestamps, screenshots or translated titles.
 * Keep every demonstrated round separate. Never copy a touch to an unobserved position. */
internal fun Script.recordedSeries(): List<RecordedSeries> {
    if (steps.size < 4 || steps.any { it.onTimeout == TimeoutAction.JUMP || it.onTimeout == TimeoutAction.SKIP_NEXT })
        return emptyList()
    val signals = steps.map { it.signal() }
    val found = mutableListOf<RecordedSeries>()
    var i = 0
    while (i + 4 <= steps.size) {
        val candidate = (2..minOf(6, (steps.size-i)/2)).firstNotNullOfOrNull { width ->
            val pattern = signals.subList(i, i + width).filterNotNull()
            if (pattern.size != width) return@firstNotNullOfOrNull null
            val goal = intent(pattern) ?: return@firstNotNullOfOrNull null
            var rounds = 1
            while (rounds < 99 && i + width * (rounds+1) <= steps.size &&
                pattern.indices.all { signals[i + rounds * width + it] == pattern[it] }) rounds++
            if (rounds < 2) null else RecordedSeries(this, i, width, rounds, goal)
        }
        if (candidate == null) i++ else {
            found += candidate
            i += candidate.body.size
        }
    }
    return found
}

/** Enforced on import, editing and playback, independently of the advisory UI. */
internal fun Step.validateSeries() {
    require(kind == Kind.LOOP && count == 1 && demonstratedWidth in 2..6 &&
        yes.size % demonstratedWidth == 0 && yes.size / demonstratedWidth in 2..99 &&
        no.isEmpty() && sharedGroup == null && otherwiseImage.isEmpty() &&
        onTimeout == TimeoutAction.PAUSE) { "录制循环的结构或次数无效" }
    val patterns = yes.map {
        require(!it.allowRetry && !it.fuzzy && it.image.isEmpty() && it.onTimeout == TimeoutAction.PAUSE) {
            "录制循环要求精确文字、超时暂停且禁止重试"
        }
        requireNotNull(it.signal()) { "录制循环只能使用已验证的导航、领取或关闭操作" }
    }.chunked(demonstratedWidth)
    val goal = requireNotNull(intent(patterns.first())) { "录制循环缺少清晰的操作和返回路径" }
    require(patterns.all { it == patterns.first() }) { "各轮操作和结果必须一致" }
    require(otherwiseText.isEmpty() || goal == LoopIntent.CLAIM &&
        (otherwiseText == ALL_CLAIMED || otherwiseText == NONE_AVAILABLE)) { "缺少明确的全部完成标志" }
}

internal fun Step.exitGuard(first: Step): Step? {
    if (otherwiseText.isBlank()) return null
    // IF checks both states on each frame. Absence waits, ambiguity pauses. The actual action
    // subsequently rechecks its own recorded region and verifies the recorded destination.
    return Step("核对领取状态", Kind.IF, x = first.x, y = first.y,
        text = "$CLAIM|一键领取|一鍵領取|全部领取|全部領取|一括受取|Claim all|Collect all",
        otherwiseText = otherwiseText, timeoutMs = first.timeoutMs, enhance = first.enhance,
        stableObservation = true, onTimeout = TimeoutAction.PAUSE)
}
