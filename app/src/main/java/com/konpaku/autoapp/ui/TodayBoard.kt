package com.konpaku.autoapp.ui

import com.konpaku.autoapp.data.*
import java.time.Instant
import java.time.LocalDate

internal data class TodayTask(
    val plan: FlowPlan,
    val date: LocalDate,
    val part: FlowPart?,
    val title: String,
    val record: TaskRecord?,
    val deferred: Boolean = false,
    val effectiveInputs: Map<String,String>? = null,
) {
    val state get() = record?.state ?: TaskState.PENDING
    val rounds get() = part?.repeatCount ?: 1
    val scriptId get() = part?.scriptId ?: plan.launchId
    val attention get() = record?.needsAttention == true
}

internal data class TodayGame(val game: Game, val rows: List<TodayTask>) {
    val total = rows.count { it.part != null }
    val done = rows.count { it.part != null && it.state == TaskState.VERIFIED }
    val issue = rows.firstOrNull { it.attention }
    val next = rows.firstOrNull { it.state == TaskState.RUNNING } ?: issue ?:
        rows.firstOrNull { it.part != null && it.state != TaskState.VERIFIED }
}

internal data class TodayBoard(
    val selected: Int,
    val rows: List<TodayTask>,
    val remainingMs: Long?,
    val latest: RunReport?,
) {
    val games = rows.groupBy { it.plan.game.pkg }.values.map { TodayGame(it.first().plan.game,it) }
    val total = games.sumOf { it.total }
    val verified = games.sumOf { it.done }
    val remaining = total - verified
    val checks = rows.mapNotNull { it.record?.takeIf { r -> r.state == TaskState.REVIEW } }
    private val held = rows.filter { it.state == TaskState.REVIEW }.map { it.plan.game.pkg }.toSet()
    private val runnable = rows.filter { it.part != null && !it.deferred && it.state != TaskState.VERIFIED && it.plan.game.pkg !in held }
    val waiting = rows.count { it.part != null && it.deferred && it.state != TaskState.VERIFIED }
    val waitingOnly = waiting > 0 && runnable.isEmpty() && checks.isEmpty()
    val waitingNote = rows.firstNotNullOfOrNull { if (it.deferred) it.record?.branchLabel() else null }
    val canContinueOthers = held.isNotEmpty() && runnable.isNotEmpty()
    val failures = rows.count { it.state == TaskState.FAILED }
    val running = rows.firstOrNull { it.state == TaskState.RUNNING }

    /** A reset while the app is open must not authorize a newly due task, even in the same plan. */
    fun matches(runs: List<BatchRun>): Boolean {
        if (running != null || runnable.isEmpty()) return false
        val expected = runnable
        val actual = runs.flatMap { run -> run.items.filter { it.part != null }.map { run to it } }
        return expected.size == actual.size && expected.indices.all { i ->
            val row = expected[i]
            val (run,item) = actual[i]
            run.mode == BatchMode.REMAINING && row.plan == run.plan && row.date == run.date &&
                row.part == item.part && item.rounds == row.rounds && item.script.id == row.scriptId &&
                row.effectiveInputs == item.script.effectiveArguments(item.part?.arguments.orEmpty())
        }
    }
}

/** Use the game calendar and stable flow-slot IDs. Grouping for display must not regroup playback. */
internal fun todayBoard(
    snapshot: LedgerSnapshot, flows: List<FlowPlan>, scripts: List<Script>, time: Instant,
): TodayBoard {
    val selected = snapshot.ordered(flows).filter { it.id in snapshot.selected }
    val byId = scripts.associateBy { it.id }
    val days = selected.associate { it.id to snapshot.setting(it.game).dateAt(time) }
    val rows = selected.flatMap { plan ->
        val day = days.getValue(plan.id)
        val eligible = plan.todaysParts(day)
        buildList {
            val startup = plan.launchId.takeIf { eligible.isNotEmpty() && it.isNotEmpty() }?.let {
                snapshot.record(plan,day,null,byId[it])
            }
            val heldLaunch = startup?.deferredFor(day,time) == true
            if (eligible.isNotEmpty() && plan.launchId.isNotEmpty())
                add(TodayTask(plan,day,null,byId[plan.launchId]?.name ?: "缺少启动脚本",startup,heldLaunch))
            val possible = mutableSetOf<String>()
            for (part in eligible) {
                val record = snapshot.record(plan,day,part,byId[part.scriptId])
                val deferred = heldLaunch || record?.deferredFor(day,time) == true ||
                    (part.requiresId.isNotEmpty() && part.requiresId !in possible)
                if (!deferred) possible += part.id
                val script = byId[part.scriptId]
                val inputs = runCatching { script?.effectiveArguments(part.arguments) }.getOrNull()
                add(TodayTask(plan,day,part,script?.name ?: "缺少脚本",record,deferred,inputs))
            }
        }
    }
    val history = snapshot.history.filter { it.planId in days && it.date == days[it.planId].toString() }
    val batch = history.maxByOrNull { it.updatedAt }?.runId
    val latest = batch?.let { id ->
        history.filter { it.runId == id }.takeIf { group ->
            group.none { it.state == TaskState.PENDING || it.state == TaskState.RUNNING }
        }?.let(::RunReport)
    }
    return TodayBoard(selected.size,rows,estimate(rows,snapshot.history,time),latest)
}

private data class TimingKey(val pkg: String,val scriptId: String,val rounds: Int,val launch: Boolean)

/** Recent median of successful attempts only. Missing samples never become a zero-second forecast. */
private fun estimate(rows: List<TodayTask>, history: List<TaskRecord>, now: Instant): Long? {
    if (rows.any { it.state == TaskState.REVIEW || it.deferred }) return null
    val durations = history.filter { it.state == TaskState.VERIFIED && it.planId.isNotEmpty() &&
        it.detail != TaskDetail.ASSISTED && it.detail != TaskDetail.CONDITION &&
        it.updatedAt <= now.toEpochMilli() && it.startedAt >= 0 && it.updatedAt - it.startedAt in 1..7_200_000L }
        .groupBy { TimingKey(it.pkg,it.scriptId,it.rounds,it.isLaunch) }
        .mapValues { (_,sample) ->
            val sorted = sample.sortedByDescending { it.updatedAt }.take(5).map { it.updatedAt-it.startedAt }.sorted()
            (sorted[(sorted.size-1)/2] + sorted[sorted.size/2])/2
        }
    var total = 0L
    for (plan in rows.groupBy { it.plan.id }.values) {
        if (plan.none { it.part != null && it.state != TaskState.VERIFIED }) continue
        val current = plan.firstOrNull { it.state == TaskState.RUNNING }
        for (row in plan) {
            if (row.part == null && current?.part != null || row.part != null && row.state == TaskState.VERIFIED) continue
            val median = durations[TimingKey(row.plan.game.pkg,row.scriptId,row.rounds,row.part == null)] ?: return null
            val elapsed = if (row.state == TaskState.RUNNING)
                (now.toEpochMilli()-requireNotNull(row.record).startedAt).coerceAtLeast(0) else 0
            total += (median - elapsed).coerceAtLeast(1)
        }
    }
    return total
}
