package com.konpaku.autoapp.data

import com.konpaku.autoapp.ui.todayBoard
import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BranchExitTest {
    @get:Rule val temp = TemporaryFolder()
    private val game = Game("example.branch", "示例")
    private val step = Step("条件", Kind.IF, text="开放", otherwiseText="准备中",
        yes=listOf(Step("确认")), noExit=BranchExit(BranchAction.DELAY,15))
    private val daily = Script(game, "每日", listOf(step))
    private val other = Script(game, "其他", listOf(Step("进入")))
    private val scripts = listOf(daily,other)
    private val first = FlowPart(daily.id)
    private val child = FlowPart(other.id,requiresId=first.id)
    private val free = FlowPart(other.id)
    private val plan = FlowPlan(game, "日常", parts = listOf(first,child,free))
    private val flows = listOf(plan)
    private val zone = ZoneId.of("UTC")
    private var now = Instant.parse("2026-05-06T10:00:00Z")
    private val ledger by lazy { DailyLedger(temp.root){now}.apply {
        configure(listOf(plan.id),setOf(plan.id))
        setDay(game,GameDay("UTC",4))
    } }

    private fun exit(action: BranchAction, minutes: Int = 15): TaskRecord {
        val run = ledger.planBatch(flows,scripts,BatchMode.ALL).single()
        val progress = BatchProgress(ledger,run)
        progress.begin(0,daily,1)
        val report = requireNotNull(step.copy(noExit=BranchExit(action,minutes))
            .exitAfter(false,NumberReading(42,4,false,1)))
        val done = action == BranchAction.DONE
        progress.end(0,done,if(done) "" else report.reason,1,"",true,branch=report)
        assertEquals(done,progress.mayBegin(1))
        assertTrue(progress.mayBegin(2))
        return requireNotNull(ledger.snapshot.value.record(plan,run.date,first))
    }

    @Test fun sameDayRecheckKeepsOnlyPreviouslyVerifiedRounds() {
        val multi=plan.copy(parts=listOf(first.copy(repeatCount=3)))
        val run=ledger.planBatch(listOf(multi),scripts,BatchMode.ALL).single()
        val book=BatchProgress(ledger,run)
        book.begin(0,daily,3)
        ledger.verifiedRound(run,0,1)
        val signal=checkNotNull(step.exitAfter(false,null))
        book.end(0,false,signal.reason,1,"",true,branch=signal)
        now=now.plusSeconds(1200)
        val next=ledger.planBatch(listOf(multi),scripts,BatchMode.REMAINING).single()
        BatchProgress(ledger,next).begin(0,daily,3)
        assertEquals(1,ledger.snapshot.value.record(multi,run.date,multi.parts.first())?.completedRounds)
    }

    @Test fun untouchedDefaultContinuesAndNonBranchRulesCannotTerminate() {
        assertNull(step.exitAfter(true,null))
        val restored = Json.decodeFromString<Step>(Json.encodeToString(step))
        assertEquals(step,restored)
        assertThrows(IllegalArgumentException::class.java) { step.copy(kind=Kind.TAP).checkExits() }
        assertThrows(IllegalArgumentException::class.java) { BranchExit(BranchAction.DELAY,0) }
    }

    @Test fun delayedTaskAndItsDependentOnlyBecomeAvailableWhenDue() {
        val event = exit(BranchAction.DELAY)
        assertEquals(TaskState.SKIPPED,event.state)
        assertTrue(event.reason.contains("实测 42"))
        assertEquals(now.plusSeconds(900).toEpochMilli(),event.retryAt)
        val restart = DailyLedger(temp.root) { now }
        now = now.plusSeconds(899)
        val remaining = restart.planBatch(flows,scripts,BatchMode.REMAINING)
        assertEquals(free,remaining.single().items.single().part)
        val board = todayBoard(restart.snapshot.value,flows,scripts,now)
        assertEquals(2,board.waiting)
        assertTrue(board.matches(remaining))
        now = now.plusSeconds(1)
        assertFalse(board.matches(restart.planBatch(flows,scripts,BatchMode.REMAINING)))
        assertEquals(3,restart.planBatch(flows,scripts,BatchMode.REMAINING).single().items.size)
    }

    @Test fun skipTodayPersistsUntilGameDayChangesAndAllRemainsManualOverride() {
        val event = exit(BranchAction.TODAY)
        assertNull(event.wake())
        assertEquals(1,ledger.scheduledQueue(flows,scripts).single().items.size)
        assertEquals(3,ledger.planBatch(flows,scripts,BatchMode.ALL).single().items.size)
        now = Instant.parse("2026-05-07T04:00:00Z")
        assertEquals(3,ledger.scheduledQueue(flows,scripts).single().items.size)
    }

    @Test fun completionIsExplicitEvenAfterNavigationAndLaterIsNotDone() {
        assertEquals(BranchAction.LATER,exit(BranchAction.LATER).branchAction)
        assertEquals(3,ledger.scheduledQueue(flows,scripts).single().items.size)
        val done = exit(BranchAction.DONE)
        assertEquals(TaskState.VERIFIED,done.state)
        assertEquals(TaskDetail.CONDITION,done.detail)
        assertEquals(listOf(child,free),ledger.scheduledQueue(flows,scripts).single().items.map { it.part })
    }

    @Test fun retryWakeOnlySelectsOriginalDueTaskAndRejectsStaleEvents() {
        val wake = requireNotNull(exit(BranchAction.DELAY).wake())
        now = now.plusSeconds(900)
        val due = ledger.planBatch(flows,scripts,BatchMode.REMAINING,listOf(wake))
        assertEquals(first,due.single().items.single().part)
        ledger.validate(due,flows,scripts,true)
        exit(BranchAction.LATER)
        assertTrue(ledger.planBatch(flows,scripts,BatchMode.REMAINING,listOf(wake)).isEmpty())
    }

    @Test fun automaticRecheckCanFinishOriginalDependentsButNoUnrelatedOrNewSlots() {
        val run = ledger.planBatch(flows,scripts,BatchMode.REMAINING).single()
        val wake = requireNotNull(exit(BranchAction.DELAY).wake()).includeChildren(run,false)
        now = now.plusSeconds(900)
        val added = FlowPart(other.id,requiresId=first.id)
        val changed = plan.copy(parts=plan.parts+added)
        val due = ledger.planBatch(listOf(changed),scripts,BatchMode.REMAINING,listOf(wake))
        assertEquals(listOf(first,child),due.single().items.map { it.part })
    }

    @Test fun heldLaunchSuppressesPlanAndItsOriginalSlotsCanResume() {
        val startup = Script(game,"开场",listOf(step))
        val apps = scripts+startup
        val flow = plan.copy(launchId=startup.id)
        val run = ledger.planBatch(listOf(flow),apps,BatchMode.REMAINING).single()
        val progress = BatchProgress(ledger,run)
        progress.begin(0,startup,1)
        val report = requireNotNull(step.exitAfter(false,null))
        progress.end(0,false,report.reason,1,"",false,branch=report)
        assertFalse(progress.mayBegin(1))
        assertTrue(ledger.planBatch(listOf(flow),apps,BatchMode.REMAINING).isEmpty())
        val board = todayBoard(ledger.snapshot.value,listOf(flow),apps,now)
        assertTrue(board.waitingOnly)
        val wake = requireNotNull(ledger.snapshot.value.record(flow,run.date,null)?.wake()).includeChildren(run,true)
        now = now.plusSeconds(900)
        val later = flow.copy(parts=flow.parts+FlowPart(other.id))
        assertEquals(run.items,ledger.planBatch(listOf(later),apps,BatchMode.REMAINING,listOf(wake)).single().items)
    }

    @Test fun resetCancelsDelayedWake() {
        now = Instant.parse("2026-05-07T03:45:00Z")
        val record = exit(BranchAction.DELAY)
        assertEquals(BranchAction.TODAY,record.branchAction)
        assertNull(record.wake())
    }

    @Test fun automaticRecheckDoesNotConsumeNormalAlarmOrSurviveTurningOff() {
        val wake = requireNotNull(exit(BranchAction.DELAY).wake())
        val rule = BatchSchedule(mode=ScheduleMode.AUTO,hour=8)
        val alarm = AlarmTicket(rule,zoneId=zone.id,wakes=listOf(wake))
            .plan(rule,now,zone,true,"2026-05-06")
        assertTrue(alarm.branchOnly)
        assertEquals(wake.at,alarm.due)
        val due = Instant.ofEpochMilli(alarm.due)
        assertEquals(AlarmDecision.RUN,alarm.decision(alarm.id,due,zone,true))
        assertEquals(AlarmDecision.REMIND,alarm.decision(alarm.id,due,zone,false))
        assertEquals(AlarmDecision.IGNORE,alarm.decision("stale",due,zone,true))
        val next = alarm.plan(rule,due,zone,true)
        assertFalse(next.branchOnly)
        assertEquals(Instant.parse("2026-05-07T08:00:00Z").toEpochMilli(),next.due)
        assertTrue(alarm.plan(BatchSchedule(),now,zone,true).wakes.isEmpty())
        assertTrue(alarm.plan(rule.copy(mode=ScheduleMode.REMIND),now,zone,true).wakes.isEmpty())
    }
}
