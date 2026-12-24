package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step
import com.konpaku.autoapp.data.StepAddress
import com.konpaku.autoapp.recorder.RecordingChange
import com.konpaku.autoapp.recorder.RecordingPlan
import com.konpaku.autoapp.recorder.RecordingProposal

internal enum class ReviewStatus(val label: String) {
    SKIPPED("略过"), MATCHED("已匹配"), INCOMPLETE("待验证"), PROBLEM("需修正")
}

internal data class ChildReview(val positive: Boolean, val item: ReviewItem)

/** A parent may be flagged solely because a child failed. Take the user to the concrete issue. */
internal fun List<ReviewItem>.reviewTargets(): Set<StepAddress> = buildSet {
    fun visit(row: ReviewItem, address: StepAddress) {
        if (!row.needsReview) return
        val children = row.children.filter { it.item.needsReview }
        if (children.isEmpty()) add(address)
        else children.forEach { visit(it.item,StepAddress(it.item.index,address,it.positive)) }
    }
    for (row in this@reviewTargets) visit(row,StepAddress(row.index))
}

/** An observed pass rate, never a probability inferred from a self match. */
internal data class RepeatEvidence(val tested: Int, val passed: Int, val shifted: Boolean = false) {
    init { require(tested >= 0 && passed in 0..tested) }
    val score get() = if (tested == 0) null else passed * 100 / tested
    val reliable get() = tested > 0 && passed == tested && !shifted
    val text get() = when {
        tested == 0 -> "缺少独立同页样本 · 下次点击前稍作停留，动态背景可多采几帧"
        shifted -> "复测命中 $passed/$tested · 点击位置改变，请核对重复目标"
        else -> "同页复测 $passed/$tested · 通过率 $score%"
    }
}

internal data class ReviewItem(
    val index: Int,
    val status: ReviewStatus,
    val detail: String,
    val before: String = "",
    val after: String = "",
    val proposal: RecordingProposal? = null,
    val children: List<ChildReview> = emptyList(),
    val repeat: RepeatEvidence? = null,
    val notice: NoticeSample? = null,
    // Keep the original check separate from warnings folded into a parent for the full list.
    val observed: ReviewStatus = status,
    val configuration: List<HealthIssue> = emptyList(),
) {
    val needsReview: Boolean get() = status >= ReviewStatus.INCOMPLETE || repeat?.reliable == false ||
        children.any { it.item.needsReview }
}

/** A simulated hit only authorizes suggesting a check. Never replace an action, a user's
 * rule or a branch with an inferred route. The normal save path checks the revision again. */
internal fun Script.reviewPlan(rows: List<ReviewItem>, original: RecordingPlan): RecordingPlan {
    val safe = rows.mapNotNull { row ->
        val proposal = row.proposal ?: return@mapNotNull null
        val step = steps.getOrNull(row.index) ?: return@mapNotNull null
        if (proposal.index != row.index || proposal.length != 1 || step.manual || step.reviewHint != null || !step.enabled ||
            !step.verifyResult || !step.kind.isTap() || step.breakAfter) return@mapNotNull null
        val replacement = proposal.replacement
        val allowed = when (proposal.kind) {
            RecordingChange.MASK -> {
                val single = replacement.singleOrNull()
                single != null && row.repeat?.let { it.tested >= 2 && !it.shifted && !it.reliable } == true &&
                    step.canCalibrateIcon() && single.enhance.weighted && single.enhance.mask.isNotEmpty() &&
                    !single.enhance.autoMaskDisabled && single.copy(enhance = step.enhance) == step
            }
            RecordingChange.WAIT -> row.status == ReviewStatus.MATCHED && replacement.size == 2 &&
                replacement.last() == step && replacement.first().observation()
            RecordingChange.FINISH -> when (replacement.size) {
                2 -> row.status == ReviewStatus.MATCHED && replacement.first() == step && replacement.last().observation()
                1 -> {
                    val changed = replacement.single()
                    row.status == ReviewStatus.INCOMPLETE && changed.outcome != null &&
                        step.resultMarker(steps.getOrNull(row.index + 1)) == null && changed.copy(outcome = null) == step
                }
                else -> false
            }
            else -> false
        }
        proposal.takeIf { allowed }
    }.distinctBy { it.index }.sortedBy { it.index }
    return RecordingPlan(this, safe, original.findings, original.finish)
}

private fun Step.observation() = enabled && stableObservation && kind in setOf(Kind.WAIT_TEXT, Kind.WAIT_IMAGE)
