package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.Outcome
import com.konpaku.autoapp.data.ResultSense

/** Null evidence is ambiguous. It must not count as disappearance. */
internal fun Outcome.satisfied(before: Boolean, present: (Outcome) -> Boolean?): Boolean {
    val tests = listOf(this) + more
    fun met(item: Outcome): Boolean {
        val seen = present(item) ?: return before
        return if (item.sense == ResultSense.APPEARS) seen else !seen
    }
    // Before an ALL transition, a missing reference cannot be used to prove a later change.
    if (before && all && tests.any { it.sense != ResultSense.APPEARS && met(it) }) return true
    return if (all) tests.all(::met) else tests.any(::met)
}

internal fun changedPixels(total: Int, altered: Int, threshold: Float): Boolean =
    total > 0 && altered.toFloat() / total >= (1f - threshold).coerceIn(.04f, .8f)
