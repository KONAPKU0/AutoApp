package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step

/** Top-level indices stay in the source script's coordinate system, even when editing in place. */
internal data class TrialSection(val first: Int, val last: Int, val append: Boolean = false, val real: Boolean = false) {
    val indices get() = first..last
    fun validate(script: Script) {
        require(first <= last && script.steps.getOrNull(first)?.enabled == true &&
            script.steps.getOrNull(last)?.enabled == true) { "请选择启用的起点和终点，终点不能早于起点" }
    }
    fun allows(index: Int) = index in indices

    companion object {
        const val READY = "区间已到达终点"
        fun selection(indices: Set<Int>): TrialSection? {
            if (indices.isEmpty()) return null
            val first = indices.min()
            val last = indices.max()
            return if (first >= 0 && last.toLong() - first + 1 == indices.size.toLong()) TrialSection(first,last) else null
        }
    }
}

/** A coordinate alone cannot identify the player's position. */
internal fun Step.possibleStart() = enabled && kind in setOf(Kind.TAP_TEXT,Kind.TAP_IMAGE,Kind.WAIT_TEXT,Kind.WAIT_IMAGE,Kind.IF)

internal data class StartHint(val index: Int, val x: Int, val y: Int, val side: Boolean, val page: Int?, val label: String, val reading: Int? = null)

internal fun stableStarts(first: List<StartHint>, fresh: List<StartHint>): List<StartHint> {
    val prior = first.associateBy { it.index }
    return fresh.filter { candidate ->
        val initial = prior[candidate.index]
        initial != null && initial.reading == candidate.reading && initial.page == candidate.page && initial.side == candidate.side &&
            kotlin.math.abs(initial.x - candidate.x) <= 6 && kotlin.math.abs(initial.y - candidate.y) <= 6
    }
}
