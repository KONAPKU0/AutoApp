package com.konpaku.autoapp.data

import java.time.LocalDate

/** Immutable position chosen in the editor. Always bind the original through the normal queue path. */
internal data class FlowTrial(val plan: FlowPlan, val index: Int) {
    val part get() = plan.parts[index]
    val label get() = "${plan.name} · 第 ${index+1} 项 · ${part.repeatCount} 轮"

    fun bind(source: Script): Script {
        require(plan.game.compatibleWith(source.game)) { "游戏或画面配置不同" }
        return part.bind(source)
    }

    fun checkCurrent(bound: Script, flows: List<FlowPlan>, scripts: List<Script>) {
        val original = scripts.singleOrNull { it.id == part.scriptId }
        check(original != null && flows.singleOrNull { it.id == plan.id } == plan &&
            original.parameterProblem(part.arguments) == null && original.game.compatibleWith(plan.game) &&
            bind(original) == bound) {
            "脚本或流程位置已更改，请重新选择试跑位置"
        }
    }
}

internal fun Script.trialPositions(plans: List<FlowPlan>): List<FlowTrial> =
    plans.flatMap { plan ->
        plan.parts.mapIndexedNotNull { i, part ->
            if (id == part.scriptId && game.compatibleWith(plan.game)) FlowTrial(plan,i) else null
        }
    }

/** The first non-launch row has no predecessor when a flow simply opens the game. */
internal data class FlowConnection(val toPartId: String, val previous: Script, val next: Script)

internal fun FlowPlan.connections(scripts: List<Script>, date: LocalDate): List<FlowConnection> {
    val edges = queue(scripts,date).zipWithNext()
    return todaysParts(date).takeLast(edges.size).zip(edges) { part, edge ->
        FlowConnection(part.id,edge.first.first,edge.second.first)
    }
}
