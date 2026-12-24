package com.konpaku.autoapp.data

import com.konpaku.autoapp.engine.VerifiedProgress
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** The original slot order survives report rotation. Never rebuild from today's selection alone. */
@Serializable
data class QueueCheckpoint(
    val runId: String,
    val order: List<String>,
    val selected: Set<String>,
    val plans: List<QueuedPlan>,
    val manualIntervention: Boolean = false,
) {
    /** A separate manual flow is not a replacement batch. Affected sessions may no
     * longer be at the recorded page even if no ledger slot has yet been changed. */
    internal fun afterManualFlow(runs: List<BatchRun>): QueueCheckpoint {
        val overlap = plans.any { plan -> runs.any { run ->
            plan.pkg.isBlank() || plan.pkg == run.plan.game.pkg
        } }
        return if (overlap) copy(manualIntervention = true) else this
    }

    internal fun retire(id: String, planId: String, partId: String? = null): QueueCheckpoint? {
        if (id != runId) return this
        val remaining = plans.mapNotNull { plan ->
            if (planId != plan.id) plan else if (partId == null) null else {
                val slots = plan.slots - partId
                if (slots.isEmpty()) null else plan.copy(slots = slots)
            }
        }
        return if (remaining.isEmpty()) null else copy(plans = remaining)
    }
}

@Serializable
data class QueuedPlan(
    val id: String, val date: String, val calendar: GameDay, val gameVersion: Long,
    val slots: List<String>, val digest: String, val pkg: String = "",
)

internal data class QueueRecovery(
    val ticket: QueueCheckpoint,
    val runs: List<BatchRun>,
    val pending: TaskRecord?,
    val boundary: VerifiedProgress?,
) {
    val blocked get() = pending != null && boundary == null
}

private fun FlowPlan.fingerprint(scripts: Map<String, Script>): String {
    val hash = MessageDigest.getInstance("SHA-256")
    hash.update(Json.encodeToString(this).toByteArray())
    (parts.map { it.scriptId } + launchId).filter(String::isNotBlank).distinct().forEach {
        hash.update(Json.encodeToString(scripts.getValue(it)).toByteArray())
    }
    return hash.digest().joinToString("") { "%02x".format(it) }
}

internal fun LedgerSnapshot.freezeQueue(
    runs: List<BatchRun>, scripts: List<Script>, version: (String) -> Long,
): QueueCheckpoint {
    val byId = scripts.associateBy { it.id }
    val plans = runs.map { run ->
        require(run.runId == runs.first().runId && run.items.isNotEmpty())
        QueuedPlan(run.plan.id,run.date.toString(),setting(run.plan.game),version(run.plan.game.pkg),
            run.items.map { it.part?.id ?: "@launch" },run.plan.fingerprint(byId),run.plan.game.pkg)
    }
    return QueueCheckpoint(runs.first().runId,order,selected,plans)
}

internal fun LedgerSnapshot.reconstruct(
    flows: List<FlowPlan>, scripts: List<Script>, now: Instant, version: (String) -> Long,
    read: (Script) -> VerifiedProgress?, nextId: String = UUID.randomUUID().toString(),
): QueueRecovery {
    val ticket = checkNotNull(checkpoint) { "托管断点已使用或已清除" }
    check(!ticket.manualIntervention) { "中断后同一游戏已另行启动流程，无法确认原现场。请核实进度后重新安排托管。" }
    check(selected == ticket.selected && order == ticket.order) { "所选流程或顺序已改变，请重新安排" }
    val byId = scripts.associateBy { it.id }
    var review: TaskRecord? = null
    var point: VerifiedProgress? = null
    var first = true
    val runs = ticket.plans.mapNotNull { saved ->
        val plan = checkNotNull(flows.singleOrNull { it.id == saved.id && it.id in selected }) { "原流程已删除或停用" }
        val day = setting(plan.game)
        val date = day.dateAt(now)
        check(date.toString() == saved.date && day == saved.calendar) { "游戏已跨刷新时间或日期设置已修改" }
        check(saved.gameVersion > 0 && version(plan.game.pkg) == saved.gameVersion) { "游戏版本已变化或无法核对" }
        check(plan.problem(scripts) == null && plan.fingerprint(byId) == saved.digest) { "流程、轮数或脚本已修改" }
        val active = plan.todaysParts(date).associateBy { it.id }
        val allowed = listOfNotNull("@launch".takeIf { plan.launchId.isNotBlank() }) + active.keys
        check(allowed.filter { it in saved.slots } == saved.slots) { "托管步骤顺序已改变" }
        val items = saved.slots.mapNotNull slot@ { id ->
            val part = active[id]
            val script = byId.getValue(part?.scriptId ?: plan.launchId)
            val prior = record(plan,date,part)
            check(prior?.state != TaskState.RUNNING) { "任务仍在运行" }
            // Never re-run a verified daily (including weekly progress) after interruption.
            if (prior?.state == TaskState.VERIFIED && (part != null || prior.runId == ticket.runId)) return@slot null
            if (prior?.state == TaskState.REVIEW) {
                check(first && review == null) { "多个任务需要核实，请先在托管中处理" }
                review = prior
                if (prior.runId == ticket.runId && !prior.isLaunch) {
                    point = read(script)?.takeIf { it.queueRecord(script,this,flows) == prior }
                }
            }
            first = false
            BatchItem(part,script,part?.repeatCount ?: 1)
        }
        if (items.isEmpty() || (items.none { it.part != null } && saved.slots.any { it != "@launch" } &&
                review?.planId != plan.id))
            null
        else BatchRun(plan,date,items,day.skipGameOnError,nextId,BatchMode.REMAINING,
            deferFromHome = day.deferFromHome)
    }
    check(runs.isNotEmpty() && runs.distinctBy { it.plan.id }.size == runs.size) { "原队列已没有待执行的任务" }
    return QueueRecovery(ticket,runs,review,point)
}
