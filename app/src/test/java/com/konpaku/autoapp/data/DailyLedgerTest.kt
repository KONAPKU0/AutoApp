package com.konpaku.autoapp.data

import java.io.File
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DailyLedgerTest {
    @get:Rule val temporary = TemporaryFolder()
    private val game = Game("com.example.japan", "示例甲")
    private val other = Game("com.example.cn", "示例丙")
    private val launch = Script(game, "进入主页", listOf(Step("开始")))
    private val daily = Script(game, "日常", listOf(Step("任务")))
    private val mail = Script(game, "邮件", listOf(Step("邮件")))
    private val cn = Script(other, "签到", listOf(Step("领奖")))
    private val scripts = listOf(launch, daily, mail, cn)
    private val plan = FlowPlan(game, "示例甲流程", launchId = launch.id, parts = listOf(
        FlowPart(daily.id, repeatCount = 3),
        FlowPart(mail.id, days = setOf(1)),
        FlowPart(daily.id, days = setOf(1)),
        FlowPart(mail.id, enabled = false),
    ))
    private val mainland = FlowPlan(other, "国内流程", parts = listOf(FlowPart(cn.id)))
    private val flows = listOf(plan, mainland)
    private var now = Instant.parse("2026-12-13T20:00:00Z") // Monday 05:00 in Tokyo.
    private fun read() = DailyLedger(temporary.root) { now }
    private fun setup(): DailyLedger = read().apply {
        setDay(game, GameDay("Asia/Tokyo", 5, skipGameOnError = true))
        setDay(other, GameDay("Asia/Shanghai", 5))
        configure(listOf(mainland.id, plan.id), setOf(mainland.id, plan.id))
    }

    @Test fun dateStartsExactlyAtServerResetAndUsesLocalCalendarDay() {
        val ledger = setup()
        assertEquals(LocalDate.of(2026, 12, 14), ledger.dateFor(game))
        assertEquals(LocalDate.of(2026, 12, 13), ledger.dateFor(other))
        now = now.minusMillis(1)
        assertEquals(LocalDate.of(2026, 12, 13), ledger.dateFor(game))
        assertEquals(listOf(launch to 1, daily to 3), ledger.forPlan(plan, scripts).queue)
        assertThrows(IllegalArgumentException::class.java) { GameDay(resetHour = 24) }
        assertThrows(java.time.DateTimeException::class.java) { GameDay("broken/timezone") }
    }

    @Test fun dstResetDoesNotMoveBackwardDuringRepeatedHour() {
        val calendar = GameDay("America/New_York", 1)
        val date = LocalDate.of(2026, 11, 1)
        assertEquals(date, calendar.dateAt(Instant.parse("2026-11-01T05:15:00Z")))
        assertEquals(date, calendar.dateAt(Instant.parse("2026-11-01T06:05:00Z")))
    }

    @Test fun orderedBatchSurvivesRestartAndNeverIncludesNewUnselectedFlows() {
        setup()
        val ledger = read()
        val runs = ledger.planBatch(flows + mainland.copy(id = "new"), scripts, BatchMode.REMAINING)
        assertEquals(listOf(mainland, plan), runs.map { it.plan })
        assertEquals(1, runs.distinctBy { it.runId }.size)
        assertFalse(runs.first().skipGameOnError)
        assertTrue(runs.last().skipGameOnError)
        assertEquals(listOf(launch to 1, daily to 3, mail to 1, daily to 1), runs.last().queue)
        ledger.validate(runs, flows, scripts)
        ledger.configure(listOf(plan.id, mainland.id), setOf(plan.id))
        assertEquals(listOf(plan), read().planBatch(flows, scripts, BatchMode.ALL).map { it.plan })
        assertThrows(IllegalArgumentException::class.java) { ledger.configure(listOf(plan.id), setOf(mainland.id)) }
    }

    @Test fun staleCalendarAndStaleScriptsFailBeforePlayback() {
        val ledger = setup()
        val runs = ledger.planBatch(flows, scripts, BatchMode.ALL)
        val changed = scripts.map { if (it == daily) it.copy(steps = listOf(Step("新操作"))) else it }
        assertThrows(IllegalStateException::class.java) { ledger.validate(runs, flows, changed) }
        assertThrows(IllegalStateException::class.java) { ledger.validate(runs, listOf(mainland), scripts) }
        now = now.plusSeconds(86_400)
        assertThrows(IllegalStateException::class.java) { ledger.validate(runs, flows, scripts) }
        // A run already in progress stays attached to its launch-day key.
        ledger.finish(runs.last(), 1, true)
        assertEquals("2026-12-14", ledger.snapshot.value.records.single().date)
        assertEquals(2, ledger.forPlan(plan, scripts).items.size)
    }

    @Test fun verifiedAndFailedAreTrackedByPositionNotScriptNameOrId() {
        val ledger = setup()
        val runs = ledger.planBatch(flows, scripts, BatchMode.ALL)
        ledger.beginBatch(runs)
        ledger.finish(runs.first(), 0, true)
        val jp = runs.last()
        ledger.finish(jp, 0, true)
        ledger.finish(jp, 1, true)
        ledger.mark(jp, 2, TaskState.FAILED, "找不到入口", 3, "screenshot.jpg")
        val restored = read()
        val resume = restored.planBatch(flows, scripts, BatchMode.REMAINING).single()
        assertEquals(listOf(launch to 1, mail to 1, daily to 1), resume.queue)
        assertEquals(2, resume.skipped.size)
        assertEquals(listOf(launch to 1, mail to 1),
            restored.planBatch(flows, scripts, BatchMode.FAILED).single().queue)
        restored.beginBatch(listOf(resume))
        val history = restored.snapshot.value.history.filter { it.runId == resume.runId }
        assertEquals(2, history.count { it.state == TaskState.SKIPPED })
        assertEquals(3, history.count { it.state == TaskState.PENDING })
        assertEquals(2, restored.planBatch(flows, scripts, BatchMode.ALL).size)
        assertEquals("screenshot.jpg", restored.snapshot.value.records.single { it.state == TaskState.FAILED }.failureImage)
    }

    @Test fun processDeathRequiresReviewUntilUserConfirmsWhatHappened() {
        val ledger = setup()
        val run = ledger.forPlan(plan, scripts)
        ledger.beginBatch(listOf(run))
        ledger.mark(run, 1, TaskState.RUNNING)
        ledger.updateStep(run, 1, 4, "领取奖励")
        val restored = read()
        val review = restored.snapshot.value.records.single()
        assertEquals(TaskState.REVIEW, review.state)
        assertEquals(4, review.step)
        assertEquals(TaskState.REVIEW, restored.snapshot.value.history.single { it.partId == review.partId }.state)
        val independent = restored.planBatch(flows, scripts, BatchMode.REMAINING)
        assertEquals(listOf(mainland), independent.map { it.plan })
        assertEquals(review,restored.snapshot.value.records.single())
        for (mode in listOf(BatchMode.ALL,BatchMode.FAILED)) {
            assertThrows(IllegalStateException::class.java) { restored.planBatch(flows, scripts, mode) }
        }
        assertThrows(IllegalStateException::class.java) { restored.forPlan(plan, scripts) }
        restored.resolve(review, true)
        assertThrows(IllegalArgumentException::class.java) { restored.resolve(review, false) }
        val next = read().planBatch(flows, scripts, BatchMode.REMAINING).last()
        assertEquals(listOf(launch to 1, mail to 1, daily to 1), next.queue)
    }

    @Test fun manualRetryRequiresExplicitChoiceAndDoesNotTriggerAnImmediateRun() {
        val ledger = setup()
        val run = ledger.forPlan(plan, scripts)
        ledger.mark(run, 2, TaskState.RUNNING)
        now = now.plusSeconds(4)
        ledger.finish(run, 2, false, "结果不明确", 1, "../invalid.jpg")
        val review = ledger.snapshot.value.records.single()
        assertEquals("", review.failureImage)
        assertEquals(4_000L, review.updatedAt - review.startedAt)
        ledger.resolve(review, false)
        assertEquals(TaskState.PENDING, read().snapshot.value.records.single().state)
        assertEquals(4, ledger.planBatch(flows, scripts, BatchMode.REMAINING).last().items.size)
        assertTrue(ledger.planBatch(flows, scripts, BatchMode.FAILED).isEmpty())
    }

    @Test fun allVerifiedDoesNotLaunchEitherGameOrTheEntryScript() {
        val ledger = setup()
        ledger.planBatch(flows, scripts, BatchMode.ALL).forEach { run ->
            run.items.indices.forEach { ledger.finish(run, it, true) }
        }
        assertTrue(read().planBatch(flows, scripts, BatchMode.REMAINING).isEmpty())
        assertEquals(2, ledger.planBatch(flows, scripts, BatchMode.ALL).size)
        now = now.plusSeconds(86_400)
        assertEquals(2, ledger.planBatch(flows, scripts, BatchMode.REMAINING).size)
    }

    @Test fun failedOnlyDoesNotLaunchUnattemptedTasksAfterStartupError() {
        val ledger = setup()
        ledger.mark(ledger.forPlan(plan, scripts), 0, TaskState.FAILED, "启动失败")
        val retry = ledger.planBatch(flows, scripts, BatchMode.FAILED).single()
        assertEquals(listOf(launch to 1), retry.queue)
    }

    @Test fun unreadableFileDoesNotBecomeAnEmptyDay() {
        val file = File(temporary.root, "tasks.json")
        file.writeText("{")
        val ledger = read()
        assertThrows(IllegalStateException::class.java) { ledger.forPlan(plan, scripts) }
        assertThrows(IllegalStateException::class.java) { ledger.planBatch(flows, scripts, BatchMode.ALL) }
        assertThrows(IllegalStateException::class.java) { ledger.configure(emptyList(), emptySet()) }
        assertEquals("{", file.readText())
    }
}
