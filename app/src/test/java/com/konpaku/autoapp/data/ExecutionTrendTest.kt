package com.konpaku.autoapp.data

import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

/** Synthetic calendars and ledger entries only. No production packages, task names or screenshots. */
class ExecutionTrendTest {
    private val now = Instant.parse("2026-04-30T12:00:00Z")
    private val today = LocalDate.parse("2026-04-30")
    private val utc = GameDay("UTC", 4)
    private val base = LedgerSnapshot(settings = mapOf("alpha" to utc, "beta" to utc))
    private fun item(
        ago: Int = 0, pkg: String = "alpha", state: TaskState = TaskState.VERIFIED,
        detail: TaskDetail = TaskDetail.AUTOMATIC, id: String = "daily", attempt: Int = 0, step: Int = 2,
    ): TaskRecord {
        val at = now.minusSeconds(ago * 86400L).toEpochMilli() - 10000L + attempt
        return TaskRecord("run-$ago-$attempt", today.minusDays(ago.toLong()).toString(),
            pkg, pkg.uppercase(), "plan", "Demo", "part-$id", id, "Script $id", 1,
            state, at, at + 1000, step = step, detail = detail)
    }

    @Test fun multiWeekWindowsUseRecordedCalendarDaysAndKeepMissingGamesVisible() {
        val alpha = (0..36).map { item(it) }
        val beta = listOf(0, 4, 7, 10, 14, 25, 29, 30).map { item(it, "beta", detail = TaskDetail.CONDITION) }
        val snapshot = base.copy(history = alpha + beta + listOf(
            item(2, "beta").copy(date = "not-a-date"),
            item(-1, "beta"),
            item(3, "beta").copy(planId = "")
        ))
        val week = snapshot.executionTrends(now, 7, mapOf("gamma" to "New game")).associateBy { it.pkg }
        assertEquals(7, week.getValue("alpha").automaticDays)
        assertEquals(2, week.getValue("beta").observedDays)
        assertEquals(0, week.getValue("beta").automaticDays)
        assertEquals(0, week.getValue("gamma").coveredDays)
        assertTrue(week.getValue("gamma").days.all { it.signal == DaySignal.MISSING })
        val month = snapshot.executionTrends(now, 30, onlyGame = "beta").single()
        assertEquals(today.minusDays(29), month.days.first().date)
        assertEquals(today, month.days.last().date)
        assertEquals(7, month.coveredDays)
        assertEquals(7, month.taskCounts[DaySignal.CONDITION])
        assertEquals(23, month.days.count { it.signal == DaySignal.MISSING })
        assertThrows(IllegalArgumentException::class.java) { snapshot.executionTrends(now, 0) }
    }

    @Test fun sameInstantFallsOnDifferentGameDaysAndCrossResetRunsKeepTheirOriginalDay() {
        val boundary = Instant.parse("2026-04-29T20:00:00Z")
        val prior = boundary.minusMillis(1)
        val lateFinish = item(1).copy(startedAt = prior.toEpochMilli(), updatedAt = boundary.toEpochMilli())
        val snapshot = LedgerSnapshot(
            settings = mapOf("alpha" to GameDay("Asia/Taipei",4), "beta" to GameDay("Asia/Tokyo",4)),
            history = listOf(lateFinish, item(0,"beta"), item(7))
        )
        val before = snapshot.executionTrends(prior,7).associateBy { it.pkg }
        assertEquals(today.minusDays(1), before.getValue("alpha").days.last().date)
        assertEquals(today, before.getValue("beta").days.last().date)
        assertEquals(2, before.getValue("alpha").automaticDays)
        val after = snapshot.executionTrends(boundary,7,onlyGame="alpha").single()
        assertEquals(1, after.automaticDays)
        assertEquals(DaySignal.MISSING, after.days.last().signal)
        assertEquals(lateFinish, after.days[5].entries.single())
    }

    @Test fun daylightSavingGapDoesNotInventAnExtraDay() {
        val snapshot = LedgerSnapshot(settings = mapOf("alpha" to GameDay("America/New_York",2)),
            history = listOf(item().copy(date = "2026-03-07")))
        val reset = Instant.parse("2026-03-08T07:00:00Z")
        assertEquals(DaySignal.AUTOMATIC, snapshot.executionTrends(reset.minusMillis(1),7).single().days.last().signal)
        val trend = snapshot.executionTrends(reset,7).single()
        assertEquals(LocalDate.parse("2026-03-08"), trend.days.last().date)
        assertEquals(1, trend.coveredDays)
        assertEquals(DaySignal.MISSING, trend.days.last().signal)
    }

    @Test fun retriesOnOneDayNeverInflateCoverageOrHideReviewEvenAfterManualResolution() {
        val incident = item(0,state=TaskState.REVIEW,detail=TaskDetail.UNKNOWN)
        val approved = incident.copy(state=TaskState.VERIFIED,detail=TaskDetail.ASSISTED)
        val retries = (1..18).map { item(0,attempt=it).copy(rounds=3) }
        val snapshot = base.copy(records = listOf(approved), history = listOf(incident) + retries)
        val trend = snapshot.executionTrends(now,7).single()
        assertEquals(1, trend.observedDays)
        assertEquals(1, trend.coveredDays)
        assertEquals(0, trend.automaticDays)
        assertEquals(DaySignal.REVIEW, trend.days.last().signal)
        assertEquals(18, trend.taskCounts[DaySignal.AUTOMATIC])
        assertEquals(1, trend.taskCounts[DaySignal.REVIEW])
        assertEquals(incident, trend.interrupted?.latestAtStep)
        assertEquals(listOf(approved), snapshot.records)
    }

    @Test fun skippedCopiesOldRecordsAndLaunchOnlyAreNeverPassedOffAsAutomation() {
        val rows = listOf(
            item(0,state=TaskState.SKIPPED),
            item(1,detail=TaskDetail.UNKNOWN),
            item(2,detail=TaskDetail.ASSISTED),
            item(3,detail=TaskDetail.CONDITION),
            item(4).copy(partId="@launch"),
            item(5,state=TaskState.PENDING),
            item(6,state=TaskState.RUNNING),
        )
        val trend = base.copy(history=rows).executionTrends(now,7).single()
        assertEquals(listOf(DaySignal.RUNNING, DaySignal.PENDING, DaySignal.LAUNCH_ONLY,
            DaySignal.CONDITION, DaySignal.ASSISTED, DaySignal.UNSPECIFIED, DaySignal.SKIPPED),
            trend.days.map { it.signal })
        assertEquals(0, trend.automaticDays)
        assertEquals(7, trend.coveredDays)
        assertEquals(3, trend.observedDays)
        assertEquals(1, trend.launches)
        assertEquals(6, trend.taskCounts.values.sum())
        assertNull(trend.interrupted)
    }

    @Test fun frequentInterruptionRanksDaysBeforeAttemptsAndLinksToLatestMatchingStep() {
        val isolatedRetries = (1..15).map { item(0, state=TaskState.FAILED, id="single", attempt=it, step=5) }
        val repeating = listOf(
            item(2,state=TaskState.REVIEW,id="recurring",step=3),
            item(1,state=TaskState.FAILED,id="recurring",step=3).copy(scriptName="New name"),
            item(0,state=TaskState.FAILED,id="recurring",step=8),
            item(0,state=TaskState.FAILED,id="recurring",step=8,attempt=1),
            item(0,state=TaskState.FAILED,id="recurring",step=8,attempt=2)
        )
        val otherGame = (0..6).map { item(it, "beta", TaskState.FAILED, id="single", step=1) }
        val trends = base.copy(history=isolatedRetries+repeating+otherGame).executionTrends(now,7)
        val focus = requireNotNull(trends.single { it.pkg=="alpha" }.interrupted)
        assertEquals(3,focus.scriptDays)
        assertEquals(5,focus.scriptAttempts)
        assertEquals(2,focus.stepDays)
        assertEquals(2,focus.stepAttempts)
        assertEquals(repeating[1],focus.latestAtStep)
        assertEquals(7,trends.single { it.pkg=="beta" }.interrupted?.scriptDays)
    }

    @Test fun retentionIsGlobalAndLaunchFailuresRemainActionableWithoutInventingDailyWork() {
        val removed = item(1)
        val launch = item(0,state=TaskState.FAILED,id="open",step=0).copy(partId="@launch")
        val other = (1 until TASK_HISTORY_LIMIT).map { item(0,pkg="beta",attempt=it) }
        val trend = base.copy(history=listOf(removed,launch)+other).executionTrends(now,30,onlyGame="alpha").single()
        assertEquals(1,trend.coveredDays)
        assertEquals(0,trend.automaticDays)
        assertEquals(0,trend.observedDays)
        assertTrue(trend.taskCounts.isEmpty())
        assertEquals(launch,trend.interrupted?.latestAtStep)
        assertEquals(DaySignal.FAILED,trend.days.last().signal)
    }

    @Test fun severalPlansAndMixedOutcomesStillDescribeOnlyOneGameDay() {
        val rows = listOf(
            item().copy(partId = "@launch", scriptId = "start"),
            item(),
            item(attempt = 1, detail = TaskDetail.CONDITION).copy(planId = "second"),
            item(attempt = 2, detail = TaskDetail.ASSISTED).copy(planId = "third"),
            item(attempt = 3, state = TaskState.SKIPPED).copy(planId = "fourth"),
        )
        val report = base.copy(history = rows).executionTrends(now, 7).single()
        assertEquals(1, report.coveredDays)
        assertEquals(1, report.observedDays)
        assertEquals(0, report.automaticDays)
        assertEquals(DaySignal.ASSISTED, report.days.last().signal)
        assertEquals(1, report.launches)
        assertEquals(mapOf(DaySignal.AUTOMATIC to 1, DaySignal.CONDITION to 1,
            DaySignal.ASSISTED to 1, DaySignal.SKIPPED to 1), report.taskCounts)
    }
}
