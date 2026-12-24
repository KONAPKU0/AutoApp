package com.konpaku.autoapp.data

import java.time.Instant
import java.time.LocalDate

/** In display priority order. A successful retry never erases an interrupted attempt that day. */
internal enum class DaySignal(val label: String, val symbol: String) {
    REVIEW("待核实", "核"),
    FAILED("失败", "败"),
    RUNNING("执行中", "跑"),
    PENDING("未执行", "排"),
    ASSISTED("人工协助", "助"),
    SKIPPED("跳过", "跳"),
    UNSPECIFIED("已验证，方式未知", "验"),
    CONDITION("条件已满足", "条"),
    AUTOMATIC("全自动", "自"),
    LAUNCH_ONLY("仅启动", "启"),
    MISSING("无记录", "—")
}

private fun TaskRecord.signal(): DaySignal = when (state) {
    TaskState.REVIEW -> DaySignal.REVIEW
    TaskState.FAILED -> DaySignal.FAILED
    TaskState.RUNNING -> DaySignal.RUNNING
    TaskState.PENDING -> DaySignal.PENDING
    // A skipped copy of an earlier verification may still carry detail=AUTOMATIC.
    TaskState.SKIPPED -> DaySignal.SKIPPED
    TaskState.VERIFIED -> when (detail) {
        TaskDetail.ASSISTED -> DaySignal.ASSISTED
        TaskDetail.CONDITION -> DaySignal.CONDITION
        TaskDetail.AUTOMATIC -> DaySignal.AUTOMATIC
        else -> DaySignal.UNSPECIFIED
    }
}

internal data class TrendDay(val date: LocalDate, val entries: List<TaskRecord>) {
    val signal: DaySignal = when {
        entries.isEmpty() -> DaySignal.MISSING
        entries.all { it.isLaunch && it.state == TaskState.VERIFIED } -> DaySignal.LAUNCH_ONLY
        else -> entries.minOf { it.signal() }
    }
    // A queued or skipped entry covers a calendar date but supplies no playback result.
    val observedTask: Boolean = entries.any {
        !it.isLaunch && (it.state == TaskState.VERIFIED || it.needsAttention)
    }
}

internal data class FrequentInterruption(
    val scriptDays: Int,
    val scriptAttempts: Int,
    val stepDays: Int,
    val stepAttempts: Int,
    val latestAtStep: TaskRecord,
)

private fun List<TaskRecord>.dayCount() = distinctBy { it.date }.size

/** Rank by affected game days first. A burst of retries should not bury a recurring problem. */
private fun List<TaskRecord>.frequentInterruption(): FrequentInterruption? {
    val rank = compareBy<List<TaskRecord>> { it.dayCount() }
        .thenBy { it.size }.thenBy { rows -> rows.maxOf { it.updatedAt } }
    val script = filter { it.needsAttention && it.scriptId.isNotBlank() }
        .groupBy { it.scriptId to it.isLaunch }.values.maxWithOrNull(rank) ?: return null
    val step = script.groupBy { it.step }.values.maxWith(rank)
    return FrequentInterruption(script.dayCount(), script.size, step.dayCount(), step.size,
        step.maxBy { it.updatedAt })
}

internal class ExecutionTrend(
    val pkg: String, val name: String, val clock: GameDay, val days: List<TrendDay>,
) {
    private val entries = days.flatMap { it.entries }
    val coveredDays = days.count { it.entries.isNotEmpty() }
    val observedDays = days.count { it.observedTask }
    val automaticDays = days.count { it.signal == DaySignal.AUTOMATIC }
    val taskCounts = entries.filterNot { it.isLaunch }.groupingBy { it.signal() }.eachCount()
    val launches = entries.count { it.isLaunch }
    val interrupted = entries.frequentInterruption()
}

/**
 * Snapshot.history is authoritative for past attempts. Current plans, independent failure files
 * and subsequent manual resolutions cannot reconstruct deleted days or rewrite an earlier run.
 * The run's original game date stays fixed if it finished after reset or settings later change.
 */
internal fun LedgerSnapshot.executionTrends(
    now: Instant, window: Int, known: Map<String, String> = emptyMap(), onlyGame: String = "",
): List<ExecutionTrend> {
    require(window == 7 || window == 30)
    val rows = history.takeLast(TASK_HISTORY_LIMIT).filter { it.planId.isNotBlank() && it.pkg.isNotBlank() }
    val names = rows.associate { it.pkg to it.gameName } + known
    val byGame = rows.groupBy { it.pkg }
    return names.mapNotNull { (pkg, name) ->
        if (onlyGame.isNotEmpty() && pkg != onlyGame) return@mapNotNull null
        val rule = settings[pkg] ?: GameDay()
        val today = rule.dateAt(now)
        val byDate = byGame[pkg].orEmpty().groupBy { it.date }
        val days = List(window) { index ->
            val date = today.minusDays((window - index - 1).toLong())
            TrendDay(date, byDate[date.toString()].orEmpty())
        }
        ExecutionTrend(pkg, name, rule, days)
    }.sortedWith(compareByDescending<ExecutionTrend> { it.interrupted != null }
        .thenByDescending { it.coveredDays }.thenBy { it.name }.thenBy { it.pkg })
}
