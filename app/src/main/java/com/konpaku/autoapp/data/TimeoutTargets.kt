package com.konpaku.autoapp.data

/** Return the first enabled sibling that will actually run, or size for the end of the block. */
internal fun List<Step>.afterSkip(index: Int, extra: Int): Int {
    var next = index + 1 + extra.coerceIn(0, 999)
    while (next < size && !this[next].enabled) next++
    return next.coerceAtMost(size)
}

private fun Step.lostDestination() = copy(
    onTimeout = TimeoutAction.PAUSE, jumpBy = 0, lostJump = true,
)

/**
 * Each position in the result carries its original sibling index, or null for a new step.
 * This also distinguishes duplicate names, equal actions, and two copies of the same object.
 * Never retarget an orphaned jump to whatever happened to take the deleted action's place.
 */
internal fun List<Step>.protectTimeoutTargets(
    result: List<Step>, origins: List<Int?>, end: Int = result.size,
): List<Step> {
    require(result.size == origins.size && end in 0..result.size)
    if (none { it.onTimeout == TimeoutAction.JUMP || it.onTimeout == TimeoutAction.SKIP_NEXT }) return result
    val positions = IntArray(size) { -1 }
    origins.forEachIndexed { index, old -> if (old != null) positions[old] = index }
    return result.mapIndexed { index, step ->
        val source = origins[index] ?: return@mapIndexed step
        val previous = this[source]
        when (previous.onTimeout) {
            TimeoutAction.JUMP -> {
                val to = positions.getOrNull(source + previous.jumpBy) ?: -1
                if (to <= index || !result[to].enabled) step.lostDestination()
                else step.copy(jumpBy = to - index)
            }
            TimeoutAction.SKIP_NEXT -> {
                val before = afterSkip(source, previous.skipCount)
                val to = if (before == size) end else positions[before]
                // Moving a formerly skipped confirmation *past* the target would execute it.
                val escaped = (source + 1 until before).any { old ->
                    val now = positions[old]
                    now >= 0 && result[now].enabled && (now <= index || now >= to)
                }
                when {
                    escaped || to <= index || (before < size && !result[to].enabled) -> step.lostDestination()
                    result.afterSkip(index, step.skipCount) == to -> step
                    to - index - 1 in 1..999 -> step.copy(skipCount = to - index - 1)
                    to < result.size && result[to].enabled ->
                        step.copy(onTimeout = TimeoutAction.JUMP, jumpBy = to - index)
                    else -> step.lostDestination()
                }
            }
            else -> step
        }.inheritSample(step)
    }
}

internal fun Script.replaceSibling(index: Int, replacement: Step): Script {
    val revised = steps.toMutableList().apply { this[index] = replacement.inheritSample(steps[index]) }
    return if (steps[index].enabled == replacement.enabled) copy(steps = revised)
    else copy(steps = steps.protectTimeoutTargets(revised, steps.indices.toList()))
}

internal fun Script.duplicateStep(index: Int): Script {
    val original = steps[index]
    fun fresh(step:Step):Step = step.copy(yes=step.yes.map(::fresh),no=step.no.map(::fresh))
    val duplicate = fresh(original).copy(name = original.name + " 副本", enabled = false)
    val result = steps.toMutableList().apply { add(index + 1, duplicate) }
    val origins = steps.indices.mapTo(mutableListOf<Int?>()) { it }.apply { add(index + 1, null) }
    return copy(steps = steps.protectTimeoutTargets(result, origins))
}
