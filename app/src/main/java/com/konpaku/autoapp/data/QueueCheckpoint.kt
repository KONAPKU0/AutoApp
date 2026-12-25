package com.konpaku.autoapp.data

import com.konpaku.autoapp.engine.VerifiedProgress
import com.konpaku.autoapp.engine.manualDestination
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
    val previouslyCompleted: List<String> = emptyList(),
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
    // Older queues have only a whole-flow digest, so keep their strict validation.
    val snapshots: Map<String,QueuedSlot> = emptyMap(),
)

@Serializable
data class QueuedSlot(val scriptId:String, val title:String, val digest:String)

internal fun slotSnapshot(part:FlowPart?,script:Script): QueuedSlot {
    val hash=MessageDigest.getInstance("SHA-256")
    hash.update(Json.encodeToString(part).toByteArray())
    hash.update(Json.encodeToString(script).toByteArray())
    return QueuedSlot(script.id,script.name,hash.digest().joinToString("") { "%02x".format(it) })
}

/** Delayed work is scoped to its bound execution. Keep strict checkpoint hashes for live resumes. */
internal fun taskVersion(part:FlowPart?,bound:Script):String {
    val resolved = part?.copy(arguments = bound.effectiveArguments(part.arguments).toSortedMap())
    fun withoutLabels(step:Step):Step =
        step.copy(name="",yes=step.yes.map(::withoutLabels),no=step.no.map(::withoutLabels))
    val execution = bound.copy(name="",game=bound.game.copy(name=""),steps=bound.steps.map(::withoutLabels))
    return "10:" + slotSnapshot(resolved,execution).digest
}

internal fun TaskRecord.compatibleVersion(part:FlowPart?,bound:Script): Boolean =
    slotVersion == if (slotVersion.startsWith("10:")) taskVersion(part,bound)
        else slotSnapshot(part?.copy(arguments=positionArguments),bound.copy(name=scriptName)).digest

internal data class QueueRecovery(
    val ticket: QueueCheckpoint,
    val runs: List<BatchRun>,
    val pending: TaskRecord?,
    val boundary: VerifiedProgress?,
    val changed: List<String> = emptyList(),
    val completed: List<String> = emptyList(),
    val omitted: List<String> = emptyList(),
    val currentChanged: Boolean = false,
    val canRepeatRound: Boolean = false,
    val acceptChanges: Boolean = false,
    val restartRound: Boolean = false,
) {
    val blocked get() = (pending != null && boundary == null && !(canRepeatRound && restartRound)) ||
        approvalRequired
    val approvalRequired get() = (changed.isNotEmpty() || omitted.isNotEmpty()) && !acceptChanges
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
            run.items.map { it.part?.id ?: "@launch" },"",run.plan.game.pkg,
            run.items.associate { item ->
                (item.part?.id ?: "@launch") to slotSnapshot(item.part,byId.getValue(item.script.id))
            })
    }
    return QueueCheckpoint(runs.first().runId,order,selected,plans)
}

internal fun LedgerSnapshot.reconstruct(
    flows: List<FlowPlan>, scripts: List<Script>, now: Instant, version: (String) -> Long,
    read: (Script) -> VerifiedProgress?, nextId: String = UUID.randomUUID().toString(),
): QueueRecovery {
    val ticket = checkNotNull(checkpoint) { "托管断点已使用或已清除" }
    check(!ticket.manualIntervention) { "中断后同一游戏已另行启动流程，无法确认原现场。请核实进度后重新安排托管。" }
    val activePlans = ticket.plans.map { it.id }.toSet()
    check(selected.containsAll(activePlans) && order.filter { it in activePlans } ==
        ticket.order.filter { it in activePlans }) { "待执行流程或顺序已改变，请重新安排" }
    val changed = mutableListOf<String>()
    val omitted = mutableListOf<String>()
    val completed = ticket.previouslyCompleted + records.filter { it.runId == ticket.runId && it.state == TaskState.VERIFIED && !it.isLaunch }
        .map { "${it.gameName} · ${it.scriptName} · ${it.rounds}/${it.rounds} 轮" }
    var currentChanged = false
    var canRepeatRound = false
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
        check(saved.pkg.isBlank() || saved.pkg == plan.game.pkg) { "原游戏已改变" }
        if (saved.snapshots.isEmpty()) {
            check(plan.problem(scripts) == null && plan.fingerprint(byId) == saved.digest) { "旧断点对应的流程已修改" }
        }
        val active = plan.todaysParts(date).associateBy { it.id }
        val allowed = listOfNotNull("@launch".takeIf { plan.launchId.isNotBlank() }) + active.keys
        val missing = saved.slots.filterNot { it in allowed }
        for (id in missing) {
            val original = checkNotNull(saved.snapshots[id]) { "旧断点的任务已删除或停用" }
            check(id != "@launch" && records.none {
                it.runId==ticket.runId && it.planId==plan.id && it.partId==id &&
                    it.state in setOf(TaskState.RUNNING,TaskState.REVIEW)
            }) { "「${original.title}」已移除或停用，须先核实原任务再重新安排" }
            omitted += "${plan.game.name} · ${original.title}"
        }
        val executable = saved.slots.filter { it in allowed }
        check(allowed.filter { it in saved.slots } == executable) { "待执行段顺序已改变，请重新安排" }
        val required = executable.toMutableSet()
        for (id in executable) {
            var parent = active[id]?.requiresId.orEmpty()
            while (parent.isNotEmpty() && required.add(parent)) parent=active[parent]?.requiresId.orEmpty()
        }
        val scoped = plan.copy(launchId=plan.launchId.takeIf { "@launch" in required }.orEmpty(),
            parts=plan.parts.filter { it.id in required })
        if (scoped.parts.isNotEmpty()) scoped.problem(scripts)?.let { error(it) }
        val items = executable.mapNotNull slot@ { id ->
            val part = active[id]
            val script = checkNotNull(byId[part?.scriptId ?: plan.launchId]) { "待执行脚本不存在" }
            val fingerprint = saved.snapshots[id]
            check(fingerprint != null || saved.snapshots.isEmpty()) { "缺少原任务记录" }
            check(fingerprint == null || fingerprint.scriptId == script.id) {
                "「${fingerprint?.title}」已替换为其他脚本，请先核对原任务"
            }
            val modified = fingerprint != null && fingerprint != slotSnapshot(part,script)
            val prior = record(plan,date,part,script)
            if (prior?.deferredFor(date,now)==true) return@slot null
            check(prior?.state != TaskState.RUNNING) { "任务仍在运行" }
            // Never re-run a verified daily (including weekly progress) after interruption.
            if (prior?.state == TaskState.VERIFIED && (part != null || prior.runId == ticket.runId)) return@slot null
            if (prior?.state == TaskState.REVIEW) {
                check(first && review == null) { "多个任务需要核实，请先在托管中处理" }
                review = prior
                currentChanged = modified
                if (!modified && prior.runId == ticket.runId && !prior.isLaunch) {
                    val bound = part?.bind(script) ?: script
                    point = read(bound)?.takeIf { it.queueRecord(bound,this,flows) == prior &&
                        it.round == prior.completedRounds + 1 }
                    canRepeatRound = point == null && prior.completedRounds in 1 until prior.rounds &&
                        bound.steps.firstOrNull()?.manualDestination() == true
                }
            } else if (modified) {
                changed += "${plan.game.name} · ${script.name} · ${part?.repeatCount ?: 1} 轮"
            }
            first = false
            BatchItem(part,part?.bind(script) ?: script,part?.repeatCount ?: 1)
        }
        if (items.isEmpty() || (items.none { it.part != null } && saved.slots.any { it != "@launch" } &&
                review?.planId != plan.id))
            null
        else BatchRun(plan,date,items,day.skipGameOnError,nextId,BatchMode.REMAINING,
            deferFromHome = day.deferFromHome, sources=byId)
    }
    check(runs.isNotEmpty() && runs.distinctBy { it.plan.id }.size == runs.size) { "原队列已没有待执行的任务" }
    return QueueRecovery(ticket,runs,review,point,changed=changed,completed=completed,
        omitted=omitted,currentChanged=currentChanged,canRepeatRound=canRepeatRound)
}
