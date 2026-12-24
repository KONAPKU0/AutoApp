package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*

/** The only automatic handoff is a pure lookup of a missing entry on a positively identified home. */
internal class BatchGuard {
    var managed = false
    // Set once per queue, not per step. Recheck after long waits and pauses.
    var currentGameDay: (() -> Boolean)? = null
    var allowHomeMiss = false
    var deferred = false
    var explicitCondition = false
    @Volatile var assisted = false
    @Volatile var manualInput = false
    var attemptedInput = false
    fun reset() {
        deferred = false
        explicitCondition = false
        assisted = false
        manualInput = false
        attemptedInput = false
    }

    fun mayDefer(script: Script, step: Step, round: Int, absent: Boolean): Boolean =
        managed && allowHomeMiss && !assisted && !manualInput && !attemptedInput && absent && round == 1 &&
            step === script.steps.firstOrNull { it.enabled } && !step.lostJump &&
            step.kind in setOf(Kind.TAP_TEXT,Kind.TAP_IMAGE,Kind.WAIT_TEXT,Kind.WAIT_IMAGE) &&
            step.onTimeout == TimeoutAction.INHERIT && script.recovery.mode == FailureMode.PAUSE &&
            !Safety.approval(step.text) && !Safety.blocked(step.text) &&
            !Safety.approval(step.name) && !Safety.blockedDescription(step.name)

    /** No later task may run merely because a pending result would otherwise be recorded as REVIEW. */
    fun requiresReview(verified: Boolean, acted: Boolean, explicitSkip: Boolean, failure: String): Boolean =
        managed && !verified && (acted || manualInput || (!explicitSkip && failure.isBlank()))
}
