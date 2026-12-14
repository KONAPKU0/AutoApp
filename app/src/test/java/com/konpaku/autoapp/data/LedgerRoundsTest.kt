package com.konpaku.autoapp.data

import java.time.Instant
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LedgerRoundsTest {
    @get:Rule val temporary = TemporaryFolder()
    private val game = Game("test.game", "测试")
    private val job = Script(game, "前置", listOf(Step("入口")))
    private val follow = Script(game, "后续", listOf(Step("日常")))
    private val scripts = listOf(job, follow)
    private val first = FlowPart(job.id)
    private val child = FlowPart(follow.id, requiresId = first.id)
    private val plan = FlowPlan(game, "测试", parts = listOf(first, child))
    private val changed = plan.copy(parts = listOf(first.copy(repeatCount = 3), child))
    private fun newLedger() = DailyLedger(temporary.root) { Instant.parse("2026-12-13T09:00:00Z") }

    @Test fun changedCountBlocksManualManagedAndAlreadyPreparedRunsUntilReview() {
        val ledger = newLedger()
        ledger.configure(listOf(plan.id), setOf(plan.id))
        val stale = ledger.forPlan(changed, scripts)
        val previous = ledger.forPlan(plan, scripts)
        ledger.finish(previous, 0, true)
        val snapshot = ledger.snapshot.value
        assertEquals(TaskState.VERIFIED, snapshot.record(plan, previous.date, first)?.state)
        val check = requireNotNull(snapshot.record(changed, previous.date, changed.parts.first()))
        assertEquals(TaskState.REVIEW, check.state)
        assertEquals(3, check.rounds)
        assertTrue(check.reason.contains("1 次改为 3 次"))
        assertThrows(IllegalStateException::class.java) { ledger.forPlan(changed, scripts) }
        BatchMode.values().forEach { mode ->
            assertThrows(IllegalStateException::class.java) { ledger.planBatch(listOf(changed), scripts, mode) }
        }
        assertThrows(IllegalStateException::class.java) { ledger.mark(stale, 0, TaskState.RUNNING) }
        val dependentOnly = stale.copy(items = stale.items.drop(1))
        assertFalse(BatchProgress(ledger, dependentOnly).mayBegin(0))
    }

    @Test fun acceptingUpdatedCountUnlocksDependencyAndPreservesOriginalHistory() {
        val ledger = newLedger()
        ledger.configure(listOf(plan.id), setOf(plan.id))
        val previous = ledger.forPlan(plan, scripts)
        ledger.finish(previous, 0, true)
        val review = requireNotNull(ledger.snapshot.value.record(changed, previous.date, changed.parts.first()))
        ledger.resolve(review, true)
        assertThrows(IllegalArgumentException::class.java) { ledger.resolve(review, false) }
        val reopened = newLedger()
        val run = reopened.planBatch(listOf(changed), scripts, BatchMode.REMAINING).single()
        assertEquals(listOf(child), run.items.map { it.part })
        assertTrue(BatchProgress(reopened, run).mayBegin(0))
        assertEquals(3, reopened.snapshot.value.records.single().rounds)
        assertEquals(1, reopened.snapshot.value.history.single().rounds)
    }

    @Test fun decreasingCountOrChangingUncertainWorkRequiresExplicitRetry() {
        val ledger = newLedger()
        ledger.configure(listOf(plan.id), setOf(plan.id))
        val old = ledger.forPlan(changed, scripts)
        ledger.finish(old, 0, true)
        val review = requireNotNull(ledger.snapshot.value.record(plan, old.date, first))
        assertEquals(TaskState.REVIEW, review.state)
        ledger.resolve(review, false)
        val retry = ledger.planBatch(listOf(plan), scripts, BatchMode.REMAINING).single()
        assertEquals(1, retry.items.first().rounds)
        ledger.finish(retry, 0, false, "结果未知")
        val updated = requireNotNull(ledger.snapshot.value.record(changed, old.date, changed.parts.first()))
        assertTrue(updated.reason.contains("结果未知"))
        ledger.resolve(updated, false)
        assertEquals(3, ledger.planBatch(listOf(changed), scripts, BatchMode.REMAINING).single().items.first().rounds)
    }
}
