package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Test

class BatchGuardTest {
    private val step = Step("入口",Kind.WAIT_TEXT,text="Event")
    private val script = Script(Game("example.guard","Demo"),"Example",listOf(step))
    private val guard = BatchGuard()
    private fun eligible() = guard.mayDefer(script,step,1,true)

    @Test fun offByDefaultAndOnlyTheFirstUnambiguousMissingLookupCanMoveOn() {
        assertFalse(eligible())
        guard.managed = true
        assertFalse(eligible())
        guard.allowHomeMiss = true
        assertTrue(eligible())
        assertFalse(guard.mayDefer(script,step,2,true))
        assertFalse(guard.mayDefer(script,step,1,false))
        assertFalse(guard.mayDefer(script.copy(steps=listOf(step.copy(name="准备"),step)),step,1,true))
        assertFalse(guard.mayDefer(script.copy(recovery=Recovery(FailureMode.RESTART)),step,1,true))
        for (blocked in listOf(step.copy(onTimeout=TimeoutAction.STOP),step.copy(kind=Kind.TAP),
            step.copy(lostJump=true),step.copy(text="充值"))) {
            assertFalse(guard.mayDefer(script.copy(steps=listOf(blocked)),blocked,1,true))
        }
        guard.attemptedInput = true
        assertFalse(eligible())
        guard.reset()
        assertTrue(eligible())
        guard.assisted = true
        assertFalse(eligible())
        guard.reset()
        guard.manualInput = true
        assertFalse(eligible())
    }

    @Test fun pendingDispatchAlwaysBlocksLaterItemsEvenWhenTimeoutRequestsSkip() {
        guard.managed = true
        assertTrue(guard.requiresReview(false,true,true,"skip"))
        assertTrue(guard.requiresReview(false,false,false,""))
        assertFalse(guard.requiresReview(false,false,true,"optional"))
        assertFalse(guard.requiresReview(true,true,false,""))
        guard.manualInput = true
        assertTrue(guard.requiresReview(false,false,true,"optional"))
    }
}
