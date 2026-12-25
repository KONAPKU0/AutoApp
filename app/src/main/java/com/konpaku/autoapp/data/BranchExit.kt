package com.konpaku.autoapp.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.serialization.Serializable

@Serializable
enum class BranchAction(val title: String) {
    CONTINUE("继续流程"), DONE("已完成"), TODAY("今日跳过"), LATER("稍后再试"), DELAY("延迟重查")
}

@Serializable
data class BranchExit(val action: BranchAction = BranchAction.CONTINUE, val minutes: Int = 30) {
    init { require(minutes in 1..1440) { "重查时间为 1 到 1440 分钟" } }
}

internal fun Step.checkExits() {
    if (yesExit.action == BranchAction.CONTINUE && noExit.action == BranchAction.CONTINUE) return
    require(kind == Kind.IF && pageRoutes.isEmpty() && completionGuard == null && numberRule?.use != NumberUse.SAVE) {
        "仅普通条件和数值分支支持结束脚本"
    }
}

data class BranchReport(val exit: BranchExit, val reason: String)

internal fun Step.exitAfter(positive: Boolean, reading: NumberReading?): BranchReport? {
    val selected = if (positive) yesExit else noExit
    if (selected.action == BranchAction.CONTINUE) return null
    val label = (if (positive) text else otherwiseText).take(36)
    val side = (if (positive) "条件一" else "条件二") + if (label.isNotBlank()) "「$label」" else ""
    val observed = if (reading == null) side else
        "实测 ${reading.raw} · 计算值 ${reading.value} · " + if (positive) "成立" else "否则"
    val time = if (selected.action == BranchAction.DELAY) " ${selected.minutes} 分钟" else ""
    return BranchReport(selected,"${selected.action.title}$time · $observed · $name")
}

internal fun TaskRecord.deferredFor(day: LocalDate, now: Instant): Boolean =
    state == TaskState.SKIPPED && date == day.toString() && (branchAction == BranchAction.TODAY ||
        branchAction == BranchAction.DELAY && retryAt > now.toEpochMilli())

internal fun TaskRecord.branchLabel(): String? {
    if (branchAction == BranchAction.DONE && state == TaskState.VERIFIED) return "分支已完成"
    if (state != TaskState.SKIPPED) return null
    return when (branchAction) {
        BranchAction.TODAY, BranchAction.LATER -> branchAction.title
        BranchAction.DELAY -> if (retryAt > 0L) DateTimeFormatter.ofPattern("MM-dd HH:mm")
            .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(retryAt)) + " 可重查" else "本游戏日不再重查"
        else -> null
    }
}

/** A delayed wake is scoped to an existing ledger event. It never picks up unrelated pending jobs. */
@Serializable
data class BranchWake(val plan: String, val part: String, val source: String, val date: String, val at: Long,
                      val followers: List<FlowPart> = emptyList(),
                      val followerVersions: Map<String,String> = emptyMap()) {
    /** Only slots in the original scheduled run which require this slot can follow it.
     * A deferred launch gates every slot in its originally scheduled subset. */
    internal fun includeChildren(run: BatchRun, launch: Boolean): BranchWake {
        val affected = mutableSetOf(part)
        val children = run.items.mapNotNull { it.part }.filter { slot ->
            (launch || slot.requiresId in affected) && affected.add(slot.id)
        }
        val versions = run.items.mapNotNull { item ->
            val child = item.part ?: return@mapNotNull null
            if (child.id !in affected || child.id == part) null else child.id to taskVersion(child,item.script)
        }.toMap()
        return copy(followers=children, followerVersions=versions)
    }

    internal fun matches(flow: FlowPlan, slot: FlowPart?, record: TaskRecord?, day: LocalDate) =
        record != null && flow.id == plan && record.partId == part && day.toString() == date &&
            record.runId == source && record.date == date && record.state == TaskState.SKIPPED &&
            record.branchAction == BranchAction.DELAY && record.retryAt in 1L..at &&
            (if (slot == null) record.isLaunch else slot.id == part && slot.repeatCount == record.rounds)
}

internal fun TaskRecord.wake(): BranchWake? =
    if (state == TaskState.SKIPPED && branchAction == BranchAction.DELAY && retryAt > 0)
        BranchWake(planId,partId,runId,date,retryAt) else null
