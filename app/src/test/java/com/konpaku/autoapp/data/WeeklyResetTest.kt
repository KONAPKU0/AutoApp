package com.konpaku.autoapp.data

import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class WeeklyResetTest {
    private val game = Game("example.schedule", "Demo")
    private val job = Script(game, "领取", listOf(Step("打开")))
    private val weekly = FlowPart(job.id, weeklyReset = 3)
    private val daily = FlowPart(job.id, requiresId = weekly.id)
    private val plan = FlowPlan(game, "日程", parts = listOf(weekly, daily))
    private val day = LocalDate.of(2026, 12, 16) // Wednesday
    private val config = GameDay("Asia/Tokyo", 5)
    private fun event(part: FlowPart, whenDay: LocalDate = day, state: TaskState = TaskState.VERIFIED) =
        TaskRecord("previous", whenDay.toString(), game.pkg, game.name, plan.id, plan.name,
            part.id, job.id, job.name, 1, state, 1, 2)
    private fun ledger(vararg records: TaskRecord) = LedgerSnapshot(settings = mapOf(game.pkg to config),
        records = records.toList())
    private val rollover = Instant.parse("2026-12-22T20:00:00Z")
    private fun LedgerSnapshot.runAt(now: Instant, mode: BatchMode) =
        prepare(listOf(plan),listOf(job),mode,now).single().items.map { it.part }

    @Test fun skipsOnlyWeeklySlotUntilGameResetAndCountsVerifiedPrerequisite() {
        val snapshot = ledger(event(weekly),event(daily))
        assertEquals(listOf(daily),snapshot.runAt(rollover.minusMillis(1), BatchMode.REMAINING))
        val batch = snapshot.prepare(listOf(plan),listOf(job),BatchMode.REMAINING,rollover.minusMillis(1)).single()
        assertEquals(day.plusDays(6).toString(),batch.skipped.single().date)
        assertEquals(day.toString(),snapshot.records.first().date)
        assertEquals(plan.parts,snapshot.runAt(rollover, BatchMode.REMAINING))
        assertEquals(plan.parts,snapshot.runAt(rollover.minusMillis(1), BatchMode.ALL))
    }

    @Test fun latestAttemptWinsAndUncertainOutcomeBlocksRun() {
        val snapshot = ledger(event(weekly,day.plusDays(1),TaskState.REVIEW),event(weekly))
        assertEquals(TaskState.REVIEW, snapshot.record(plan, day.plusDays(3), weekly)?.state)
        assertThrows(IllegalStateException::class.java) {
            snapshot.runAt(rollover.minusMillis(1), BatchMode.REMAINING)
        }
        val failed = ledger(event(weekly),event(weekly,day.plusDays(1),TaskState.FAILED))
        assertEquals(listOf(weekly), failed.runAt(rollover.minusMillis(1), BatchMode.FAILED))
    }

    @Test fun noBorrowingAcrossScriptsDatesOrCounts() {
        val snapshot = ledger(event(weekly))
        assertNull(snapshot.record(plan,day.minusDays(1),weekly))
        assertNull(snapshot.record(plan,day.plusDays(1),weekly.copy(scriptId="other")))
        assertEquals(TaskState.REVIEW, snapshot.record(plan,day.plusDays(2),weekly.copy(repeatCount=2))?.state)
        assertNull(snapshot.record(plan,day.plusDays(1),weekly.copy(weeklyReset=0)))
        assertNotNull(plan.copy(parts=listOf(weekly.copy(weeklyReset=8))).problem(listOf(job)))
    }

    @Test fun weekCanCrossNewYear() {
        val sunday = weekly.copy(weeklyReset=7)
        assertEquals(LocalDate.of(2026,12,27), sunday.periodStart(LocalDate.of(2027,1,1)))
        assertEquals(LocalDate.of(2027,1,3), sunday.periodStart(LocalDate.of(2027,1,3)))
    }
}
