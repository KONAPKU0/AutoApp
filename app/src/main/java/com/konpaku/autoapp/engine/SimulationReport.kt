package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*

/** A simulation checks recorded positions, never schedules a real branch or authorizes an action. */
internal fun Script.simulationPositions(): List<StepAddress> = buildList {
    fun visit(items: List<Step>, parent: StepAddress?, positive: Boolean) {
        items.forEachIndexed { index, step ->
            if (!step.enabled) return@forEachIndexed
            val address = StepAddress(index,parent,positive)
            add(address)
            if (step.pageRoutes.isEmpty() && (step.kind == Kind.IF || step.kind == Kind.LOOP)) visit(step.yes,address,true)
            if (step.kind == Kind.IF) visit(step.no,address,false)
        }
    }
    visit(steps,null,true)
}

internal enum class SimulationStatus(val title: String) {
    CONTROL("流程指令"), MATCH("录制命中"), SKIP("命中跳过条件"), CHECK("需核对"), FAILED("未通过")
}

internal data class SimulationProbe(
    val status: SimulationStatus,
    val detail: String,
    val side: Boolean? = null,
)

internal data class TestedFrame(val source: String, val probe: SimulationProbe, val incident: Boolean = false)

internal data class SimulationRow(
    val address: StepAddress,
    val source: SimulationProbe,
    val result: SimulationProbe? = null,
    val witnesses: List<TestedFrame> = emptyList(),
    val notes: List<String> = emptyList(),
    val unstable: Boolean = false,
    val origin: Scene? = null,
    val destination: Scene? = null,
) {
    // A failure screenshot can be from either side of a dispatch. Never score it as a positive test.
    val tested = witnesses.count { !it.incident && it.probe.status in setOf(SimulationStatus.MATCH,SimulationStatus.FAILED) }
    val passed = witnesses.count { !it.incident && it.probe.status == SimulationStatus.MATCH }
    val incidents = witnesses.count { it.incident }
    val status = when {
        source.status == SimulationStatus.FAILED || result?.status == SimulationStatus.FAILED -> SimulationStatus.FAILED
        source.status == SimulationStatus.CHECK || result?.status == SimulationStatus.CHECK || unstable ||
            witnesses.any { it.probe.status != SimulationStatus.MATCH || it.incident } -> SimulationStatus.CHECK
        else -> source.status
    }
    val attention get() = status == SimulationStatus.FAILED || status == SimulationStatus.CHECK
}

internal data class SimulationReport(val rows: List<SimulationRow>, val warnings: List<String>, val homeReady: Boolean = false) {
    // Group pages on the simulation worker before publishing the report to Compose.
    val graph = SceneGraph(rows)
    val failures = rows.count { it.status == SimulationStatus.FAILED }
    val checks = rows.count { it.status == SimulationStatus.CHECK }
    val matched = rows.count { it.status == SimulationStatus.MATCH }
    val skipped = rows.count { it.status == SimulationStatus.SKIP }
    val controls = rows.count { it.status == SimulationStatus.CONTROL }
    val passed = rows.sumOf { it.passed }
    val tested = rows.sumOf { it.tested }
    val incidents = rows.sumOf { it.incidents }
}

/** Revisions are comparable only when their recording and original touch identity still agree. */
internal fun Step.sameRecording(old: Step): Boolean = before.isNotBlank() && before == old.before &&
    x == old.x && y == old.y && (kind == old.kind || kind.isTap() && old.kind.isTap())

internal fun Step.simulationNotes(track: Track): List<String> = buildList {
    if (track.tested > 0) add("实际运行通过 ${track.passed}/${track.tested} · 未找到目标 ${track.targets} 次 · 结果未确认 ${track.results} 次")
    if (track.absent > 0) add("可选目标缺席 ${track.absent} 次，已从实际运行通过率排除")
    if (stableObservation) add("回放要求连续命中，单帧无法验证连续性")
    if (kind == Kind.TAP) add("按原坐标核对，请检查按钮是否可能移动")
    if (onTimeout != TimeoutAction.INHERIT) {
        val count = if (onTimeout == TimeoutAction.SKIP_NEXT) "（另跳过 $skipCount 步）" else ""
        add("超时处理 · ${onTimeout.title}$count")
    }
    if (lostJump) add("原跳转目标失效，超时将暂停")
}
