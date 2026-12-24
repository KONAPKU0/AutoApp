package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*

/** Ordered by concrete evidence. A successful self-match without another sample is neither
 * a failure nor an independent pass. The complete report remains available separately. */
internal enum class RepairReason(val title: String) {
    INTERRUPTED("运行中断"), BLOCKED("配置受阻"), MISSED("录制画面未通过"),
    SHIFTED("命中位置改变"), UNSTABLE("同页复测失败"), LOST_JUMP("跳转失效"),
    RESULT("缺少完成条件"), DEFERRED("稍后处理"), INCOMPLETE("缺少验证依据"),
}

internal data class ReviewPriority(val at: StepAddress, val reason: RepairReason, val details: List<String>)

internal fun Script.reviewPriorities(rows: List<ReviewItem>, failure: StepAddress?): List<ReviewPriority> {
    val entries = stepIndex().filterNot { it.disabled }.associateBy { it.at }
    val concerns = mutableMapOf<StepAddress, MutableList<Pair<RepairReason, String>>>()
    fun flag(at: StepAddress, why: RepairReason, detail: String) {
        if (at in entries) concerns.getOrPut(at) { mutableListOf() } += why to detail
    }
    if (failure != null && failure.parent == null)
        flag(failure, RepairReason.INTERRUPTED, "此版本上次运行在这里中断。先核对实际到达的页面，再检查目标和完成条件。")
    fun visit(row: ReviewItem, at: StepAddress) {
        val entry = entries[at] ?: return
        val step = at.step(this)
        row.configuration.filter { it.blocking }.forEach { issue ->
            issue.address?.takeIf { it.root == at.root }?.let { flag(it, RepairReason.BLOCKED, issue.reason) }
        }
        val detail = row.detail.substringBefore('\n')
        if (row.observed == ReviewStatus.PROBLEM) flag(at, RepairReason.MISSED, detail)
        val repeat = row.repeat
        if (repeat != null && repeat.tested > 0 && !repeat.reliable)
            flag(at, if (repeat.shifted) RepairReason.SHIFTED else RepairReason.UNSTABLE, repeat.text)
        if (step.lostJump) flag(at, RepairReason.LOST_JUMP, "跳转目标已失效，超时会暂停。请重新选择目标。")
        if (entry.missing && step.verifyResult)
            flag(at, RepairReason.RESULT, "选择操作后才出现的稳定文字或图标，避免把加载画面当作结果。")
        step.reviewHint?.let { flag(at, RepairReason.DEFERRED, it.detail) }
        if (row.observed == ReviewStatus.INCOMPLETE && (!step.kind.isTap() || step.verifyResult))
            flag(at, RepairReason.INCOMPLETE, detail)
        row.children.forEach { visit(it.item, StepAddress(it.item.index, at, it.positive)) }
    }
    rows.forEach { visit(it, StepAddress(it.index)) }
    return entries.keys.mapNotNull { at ->
        val ordered = concerns[at]?.sortedBy { it.first } ?: return@mapNotNull null
        ReviewPriority(at, ordered.first().first, ordered.map { it.second }.filter { it.isNotBlank() }.distinct())
    }.sortedBy { it.reason }
}

internal fun List<ReviewPriority>.nextPriority(cursor: StepAddress?): ReviewPriority? {
    if (isEmpty()) return null
    val current = indexOfFirst { it.at == cursor }
    return get((current + 1) % size)
}

/** Failure files identify the top-level step only. Never point an old failure at a revised
 * script, a child with the same ordinal, or a script that has since finished another run. */
internal fun Script.interruptedStep(record: TaskRecord?, savedAt: Long, lastResult: String?): StepAddress? {
    if (record == null || !record.needsAttention || record.scriptId != id || record.pkg != game.pkg ||
        savedAt <= 0 || savedAt > record.startedAt || record.step !in 1..steps.size ||
        !steps[record.step - 1].enabled) return null
    if (lastResult != null) {
        val stamp = lastResult.substringBefore('\t').toLongOrNull() ?: return null
        if (stamp >= record.updatedAt && !lastResult.substringAfter('\t').startsWith("已暂停 · " + record.reason))
            return null
    }
    return StepAddress(record.step - 1)
}

internal fun Script.interruptedStep(store: Store): StepAddress? = runCatching {
    val record = Reports.latest(store, this) ?: return@runCatching null
    interruptedStep(record, store.file(this, "script.json").lastModified(),
        store.file(this, "history.txt").takeIf { it.isFile }?.readLines()?.lastOrNull())
}.getOrNull()
