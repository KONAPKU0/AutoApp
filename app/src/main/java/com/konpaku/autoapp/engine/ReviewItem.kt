package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step
import com.konpaku.autoapp.recorder.RecordingChange
import com.konpaku.autoapp.recorder.RecordingPlan
import com.konpaku.autoapp.recorder.RecordingProposal

internal enum class ReviewStatus(val label: String) {
    SKIPPED("略过"), MATCHED("已匹配"), INCOMPLETE("待验证"), PROBLEM("需修正")
}

internal data class ChildReview(val positive: Boolean, val item: ReviewItem)

internal data class ReviewItem(
    val index: Int,
    val status: ReviewStatus,
    val detail: String,
    val before: String = "",
    val after: String = "",
    val proposal: RecordingProposal? = null,
    val children: List<ChildReview> = emptyList(),
)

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
