package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.recorder.*
import org.junit.Assert.*
import org.junit.Test

class ReviewItemTest {
    private val tap = Step("菜单", Kind.TAP_TEXT, x = 80, y = 40, text = "菜单",
        before = "before.png", after = "after.png")
    private val result = Outcome(text = "项目", region = Region(10, 10, 240, 120))
    private val wait = Step("等菜单", Kind.WAIT_TEXT, text = tap.text, stableObservation = true)
    private fun script(vararg steps: Step) = Script(Game("demo.review", "Demo"), "测试", steps.toList())
    private fun Script.plan(vararg rows: ReviewItem) = reviewPlan(rows.toList(), recordingPlan(null))
    private fun suggest(index: Int, kind: RecordingChange, vararg steps: Step) =
        ReviewItem(index, if (steps.size == 1) ReviewStatus.INCOMPLETE else ReviewStatus.MATCHED,
            "提示", proposal = RecordingProposal(index, kind, "建议", "说明", steps.toList()))

    @Test fun onlyAddsChecksAndKeepsTheExactInputOrder() {
        val second = tap.copy(name = "操作二", outcome = result)
        val source = script(tap, second)
        val added = tap.copy(outcome = result)
        val firstRow = suggest(0, RecordingChange.FINISH, added)
        val nextRow = suggest(1, RecordingChange.WAIT, wait, second)
        val plan = source.plan(nextRow, firstRow, firstRow)
        assertEquals(listOf(0, 1), plan.proposals.map { it.index })
        assertEquals(listOf(added, wait, second), plan.applyTo(source, setOf(0, 1)).steps)
        assertEquals(listOf(tap, wait, second), plan.applyTo(source, setOf(1)).steps)
        assertTrue(runCatching { plan.applyTo(source.copy(name = "已修改"), setOf(0)) }.isFailure)
        assertEquals(listOf(tap, second), source.steps)
    }

    @Test fun leavesManualDisabledAndExplicitlyUnverifiedActionsUntouched() {
        for (s in listOf(tap.copy(manual = true), tap.copy(enabled = false), tap.copy(reviewHint = ReviewHint("稍后处理")),
            tap.copy(verifyResult = false), tap.copy(breakAfter = true))) {
            val proposal = suggest(0, RecordingChange.FINISH, s.copy(outcome = result))
            assertTrue(script(s).plan(proposal).proposals.isEmpty())
        }
    }

    @Test fun neitherReplacesExistingEvidenceNorChangesTapCoordinates() {
        val proposal = suggest(0, RecordingChange.FINISH, tap.copy(outcome = result))
        assertTrue(script(tap.copy(outcome = Outcome("已有"))).plan(proposal).proposals.isEmpty())
        assertTrue(script(tap, wait).plan(proposal).proposals.isEmpty())
        val moved = suggest(0, RecordingChange.FINISH, tap.copy(outcome = result, x = 10))
        assertTrue(script(tap).plan(moved).proposals.isEmpty())
    }

    @Test fun rejectsBranchesLoopsAndChangesWithoutEvidence() {
        val s = tap.copy(outcome = result)
        for (kind in listOf(RecordingChange.BRANCH, RecordingChange.LOOP)) {
            assertTrue(script(s).plan(suggest(0, kind, wait, s)).proposals.isEmpty())
        }
        val valid = suggest(0, RecordingChange.FINISH, s, wait)
        assertEquals(1, script(s).plan(valid).proposals.size)
        for (status in ReviewStatus.entries - ReviewStatus.MATCHED) {
            assertTrue(script(s).plan(valid.copy(status = status)).proposals.isEmpty())
        }
        assertTrue(script(s).plan(suggest(0, RecordingChange.WAIT, s, s)).proposals.isEmpty())
    }
}
