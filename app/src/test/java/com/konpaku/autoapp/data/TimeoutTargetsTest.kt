package com.konpaku.autoapp.data

import com.konpaku.autoapp.engine.audit
import com.konpaku.autoapp.engine.checkScript
import com.konpaku.autoapp.recorder.RecordingChange
import com.konpaku.autoapp.recorder.RecordingPlan
import com.konpaku.autoapp.recorder.RecordingProposal
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class TimeoutTargetsTest {
    private val jump = Step("活动", Kind.WAIT_TEXT, text = "EVENT", onTimeout = TimeoutAction.JUMP, jumpBy = 2)
    private val range = jump.copy(onTimeout = TimeoutAction.SKIP_NEXT, jumpBy = 0, skipCount = 1)
    private val confirm = Step("确认", Kind.TAP_TEXT, text = "OK")
    private val home = Step("返回", Kind.WAIT_TEXT, text = "HOME")
    private val wait = Step("等待按钮", Kind.WAIT_TEXT, text = "OK")
    private fun script(vararg steps: Step) = Script(Game("demo.sample", "Demo"), "日常", steps.toList())

    private fun assertPaused(script: Script, index: Int = 0) {
        checkScript(script, 1, null)
        val step = script.steps[index]
        assertEquals(TimeoutAction.PAUSE, step.onTimeout)
        assertTrue(step.lostJump)
        assertEquals(0, step.jumpBy)
        assertTrue(script.audit { true }.issues.any { it.index == index && "跳转" in it.reason })
    }

    @Test fun jumpFollowsOriginalSiblingWhenCopiesAreIdentical() {
        val before = script(jump, home, home, home)
        val moved = before.move(2, 3).insertSteps(1, 0, listOf(home, home))
        val restored = Json.decodeFromString<Script>(Json.encodeToString(moved))
        assertEquals(5, restored.steps.first().jumpBy)
        val duplicated = restored.duplicateStep(0)
        assertEquals(6, duplicated.steps[0].jumpBy)
        assertEquals(5, duplicated.steps[1].jumpBy)
        assertFalse(duplicated.steps[1].enabled)
        val shortened = duplicated.changeSelected(setOf(1, 2, 3, 4, 5)) { null }
        assertEquals(1, shortened.steps[0].jumpBy)
        checkScript(shortened, 1, null)
    }

    @Test fun orphanedOrBackwardDestinationsPauseInsteadOfHittingTheirNeighbor() {
        for (source in listOf(jump, range)) {
            val before = script(source, confirm, home, home)
            assertPaused(before.changeSelected(setOf(2)) { null })
            assertPaused(before.insertSteps(2, 1, listOf(home)))
            assertPaused(before.move(2, 0), index = 1)
            assertPaused(before.replaceSibling(2, home.copy(enabled = false)))
            assertPaused(before.changeSelected(setOf(2, 3)) { it.copy(enabled = false) })
            assertPaused(before.copy(steps = before.selection(setOf(0, 1, 3))))
        }
    }

    @Test fun waitInsertedByReviewDoesNotLeaveAConfirmationBehind() {
        val proposal = RecordingProposal(1, RecordingChange.WAIT, "先等待", "", listOf(wait, confirm))
        for (source in listOf(jump, range)) {
            val before = script(source, confirm, home)
            val after = RecordingPlan(before, listOf(proposal), emptyList(), "").applyTo(before, setOf(0))
            val first = after.steps.first()
            if (source == jump) assertEquals(3, first.jumpBy) else assertEquals(2, first.skipCount)
            assertEquals(home, after.steps.last())
        }
    }

    @Test fun countsKeepTheirActualDestinationAndDoNotLeakOutOfCopiedBlocks() {
        val before = script(range, confirm, home.copy(enabled = false), home)
        val expanded = before.insertSteps(1, 0, listOf(wait, wait))
        val first = expanded.steps.first()
        assertEquals(5, expanded.steps.afterSkip(0, first.skipCount))
        val contracted = expanded.changeSelected(setOf(1, 2, 3, 4)) { null }
        assertEquals(TimeoutAction.JUMP, contracted.steps.first().onTimeout)
        assertEquals(1, contracted.steps.first().jumpBy)
        val pasted = script(home).insertSteps(0, 0, listOf(range.copy(skipCount = 999), confirm))
        assertEquals(1, pasted.steps.first().skipCount)
        assertEquals(2, pasted.steps.afterSkip(0, pasted.steps.first().skipCount))
        assertPaused(script(range, confirm, home).move(1, 2))
    }

    @Test fun jumpCanMoveIntoABranchOnlyWithItsTarget() {
        val before = script(jump, confirm, home, home)
        val kept = before.guardRange(0, 3, "OPEN", "CLOSED")
        assertEquals(jump, kept.steps.first().yes.first())
        val split = before.guardRange(0, 2, "OPEN", "CLOSED", 1)
        assertTrue(split.steps.first().yes.first().lostJump)
        assertPaused(before.guardRange(2, 2, "OPEN", "CLOSED"))
        checkScript(kept, 1, null)
        checkScript(split, 1, null)
    }

    @Test fun invalidImportedJumpCannotRunEvenInsideABranch() {
        for (distance in listOf(Int.MIN_VALUE, -1, 0, 1, 2, Int.MAX_VALUE)) {
            val nested = Step("循环", Kind.LOOP, yes = listOf(
                jump.copy(jumpBy = distance), home.copy(enabled = false)))
            assertThrows(IllegalArgumentException::class.java) {
                checkScript(script(nested, home, home), 1, null)
            }
        }
    }
}
