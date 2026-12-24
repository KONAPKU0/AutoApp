package com.konpaku.autoapp.data

import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BatchScheduleTest {
    @get:Rule val temp = TemporaryFolder()
    private val utc = ZoneId.of("UTC")
    private val shanghai = ZoneId.of("Asia/Shanghai")
    private val before = Instant.parse("2026-12-13T23:59:59Z") // 07:59:59 Monday
    private val monday = Instant.parse("2026-12-14T00:00:00Z")
    private val daily = BatchSchedule(ScheduleMode.AUTO,8,0)
    private val t = AlarmTicket().plan(daily,before,shanghai,true)

    @Test fun disabledByDefaultAndRejectsInvalidCalendar() {
        assertNull(BatchSchedule().next(before,shanghai))
        assertEquals(AlarmDecision.IGNORE,AlarmTicket().decision("",before,shanghai,true))
        assertThrows(IllegalArgumentException::class.java) { daily.copy(hour=24) }
        assertThrows(IllegalArgumentException::class.java) { daily.copy(minute=60) }
        assertThrows(IllegalArgumentException::class.java) { daily.copy(days=emptySet()) }
        assertThrows(IllegalArgumentException::class.java) { daily.copy(days=setOf(0,7)) }
    }

    @Test fun nextUsesWeekdaysAndNeverReplaysPastSlot() {
        assertEquals(monday,daily.next(before,shanghai))
        assertEquals(monday.plusSeconds(86400),daily.next(monday,shanghai))
        assertEquals(Instant.parse("2026-12-16T00:00:00Z"),
            daily.copy(days=setOf(1,3)).next(monday,shanghai))
        assertEquals(Instant.parse("2026-12-20T00:00:00Z"),daily.copy(days=setOf(7)).next(before,shanghai))
    }

    @Test fun daylightSavingsGapAndOverlapProduceOneSlotPerLocalDay() {
        val zone = ZoneId.of("America/New_York")
        val atTwo = daily.copy(hour=2,minute=30)
        assertEquals(Instant.parse("2027-03-14T07:30:00Z"),atTwo.next(Instant.parse("2027-03-14T05:00:00Z"),zone))
        val atOne = daily.copy(hour=1,minute=30)
        val early = Instant.parse("2027-11-07T05:30:00Z")
        assertEquals(early,atOne.next(early.minusSeconds(1),zone))
        assertEquals(Instant.parse("2027-11-08T06:30:00Z"),atOne.next(early,zone))
    }

    @Test fun cancelledRescheduledOrConsumedTicketNeverDispatchesAgain() {
        val saved = Json.decodeFromString<AlarmTicket>(Json.encodeToString(t))
        assertEquals(AlarmDecision.RUN,saved.decision(t.id,monday,shanghai,true))
        assertEquals(AlarmDecision.IGNORE,saved.decision(null,monday,shanghai,true))
        val disabled = saved.plan(daily.copy(mode=ScheduleMode.OFF),before,shanghai,true)
        val changed = saved.plan(daily.copy(hour=10),before,shanghai,true)
        val consumed = saved.plan(daily,monday,shanghai,true,"2026-12-14")
        for (next in listOf(disabled,changed,consumed)) {
            assertEquals(AlarmDecision.IGNORE,next.decision(t.id,monday,shanghai,true))
        }
        val rolledBack = consumed.plan(daily,before,shanghai,true)
        assertEquals(monday.plusSeconds(86400).toEpochMilli(),rolledBack.due)
    }

    @Test fun deviceTimeOrZoneChangesRequireNewAlarm() {
        assertEquals(AlarmDecision.REPLAN,t.decision(t.id,before,shanghai,true))
        assertEquals(AlarmDecision.REPLAN,t.decision(t.id,monday,utc,true))
        assertEquals(AlarmDecision.REPLAN,t.copy(due=t.due+1).decision(t.id,monday.plusSeconds(1),shanghai,true))
        val moved = t.plan(daily,monday,utc,true)
        assertEquals(monday.plusSeconds(8*3600).toEpochMilli(),moved.due)
    }

    @Test fun delayedAlarmsNeverStartLaterSessionsOrCrossMidnight() {
        assertEquals(AlarmDecision.RUN,t.decision(t.id,monday.plusSeconds(600),shanghai,true))
        assertEquals(AlarmDecision.MISSED,t.decision(t.id,monday.plusSeconds(601),shanghai,true))
        val atNight = t.plan(daily.copy(hour=23,minute=59),monday,shanghai,true)
        assertEquals(AlarmDecision.MISSED,atNight.decision(atNight.id,
            Instant.ofEpochMilli(atNight.due).plusSeconds(62),shanghai,true))
    }

    @Test fun permissionChangeCannotEscalateReminderToGameLaunch() {
        val reminder = t.plan(daily.copy(mode=ScheduleMode.REMIND),before,shanghai,true)
        val fallback = t.plan(daily,before,shanghai,false)
        for (alarm in listOf(reminder,fallback)) {
            assertFalse(alarm.exact)
            assertEquals(AlarmDecision.REMIND,alarm.decision(alarm.id,monday,shanghai,true))
        }
        assertEquals(AlarmDecision.REMIND,t.decision(t.id,monday,shanghai,false))
    }

    @Test fun onlySelectedUnfinishedTasksRunInUserOrder() {
        val ledger = DailyLedger(temp.root) { monday }
        val games = listOf("a","b","c").map { Game("demo.$it",it) }
        val scripts = games.map { Script(it,it.name,listOf(Step("等待",Kind.WAIT_TEXT,text="主页"))) }
        val plans = scripts.map { FlowPlan(it.game,it.name,parts=listOf(FlowPart(it.id))) }
        val order = plans.reversed().map { it.id }
        assertTrue(ledger.scheduledQueue(plans,scripts).isEmpty())
        ledger.configure(order,order.take(2).toSet())
        val first = ledger.scheduledQueue(plans,scripts)
        assertEquals(listOf("c","b"),first.map { it.plan.name })
        assertTrue(first.all { it.mode == BatchMode.REMAINING })
        ledger.finish(first[0],0,true)
        val left = ledger.scheduledQueue(plans,scripts)
        assertEquals("b",left.single().plan.name)
        ledger.finish(left.single(),0,true)
        assertTrue(ledger.scheduledQueue(plans,scripts).isEmpty())
    }

    @Test fun interruptedOrUnconfirmedTasksBlockScheduledRestart() {
        val ledger = DailyLedger(temp.root) { monday }
        val game = Game("demo.g","示例")
        val script = Script(game,"测试",listOf(Step("等待",Kind.WAIT_IMAGE,image="done.png")))
        val plans = listOf(FlowPlan(game,"周一任务",parts=listOf(FlowPart(script.id,days=setOf(1)))))
        val scripts = listOf(script)
        ledger.configure(plans.map { it.id },plans.map { it.id }.toSet())
        ledger.setDay(game,GameDay(shanghai.id,9))
        assertTrue(ledger.scheduledQueue(plans,scripts).isEmpty())
        ledger.setDay(game,GameDay(shanghai.id,4))
        val run = ledger.scheduledQueue(plans,scripts).single()
        ledger.mark(run,0,TaskState.RUNNING)
        assertThrows(IllegalStateException::class.java) { ledger.scheduledQueue(plans,scripts) }
        val reopened = DailyLedger(temp.root) { monday }
        assertThrows(IllegalStateException::class.java) { reopened.scheduledQueue(plans,scripts) }
        reopened.resolve(reopened.snapshot.value.records.single(),true)
        assertTrue(reopened.scheduledQueue(plans,scripts).isEmpty())
    }

    @Test fun reviewHoldsOnlyThatGameAndPreservesItsRecord() {
        val ledger = DailyLedger(temp.root) { monday }
        val scripts = listOf("a","b","c").map { Script(Game("demo.$it",it),it,listOf(Step("等待",Kind.WAIT_TEXT,text="主页"))) }
        val plans = scripts.map { FlowPlan(it.game,it.name,parts=listOf(FlowPart(it.id))) }
        ledger.configure(plans.map { it.id },plans.map { it.id }.toSet())
        ledger.mark(ledger.scheduledQueue(plans,scripts).first(),0,TaskState.RUNNING)
        val reopened = DailyLedger(temp.root) { monday }
        val runs = reopened.scheduledQueue(plans,scripts)
        assertEquals(listOf("b","c"),runs.map { it.plan.name })
        reopened.validate(runs,plans,scripts,true)
        assertEquals(TaskState.REVIEW,reopened.snapshot.value.records.single().state)
    }

    @Test fun busyWindowUsesOriginalDeadlineAndOneLiveId() {
        assertNull(t.whenIdle(monday,shanghai))
        val active=t.copy(rule=daily.copy(catchUpMinutes=30))
        val next=active.whenIdle(monday,shanghai)!!
        assertEquals(t.due,next.due)
        assertEquals(t.due+60000,next.alarmAt)
        assertEquals(AlarmDecision.IGNORE,next.decision(active.id,monday.plusSeconds(90),shanghai,true))
        assertEquals(AlarmDecision.RUN,next.decision(next.id,monday.plusSeconds(1700),shanghai,true))
        assertNull(next.whenIdle(monday.plusSeconds(1790),shanghai))
        assertEquals(AlarmDecision.MISSED,next.decision(next.id,monday.plusSeconds(1801),shanghai,true))
    }

    @Test fun laterGamesMustNotStartAfterTheirServerDayRollsOver() {
        var clock = before
        val ledger = DailyLedger(temp.root) { clock }
        val game = Game("demo.rollover","跨日")
        val script = Script(game,"示例",listOf(Step("等待",Kind.WAIT_TEXT,text="主页")))
        val plan = FlowPlan(game,"每天",parts=listOf(FlowPart(script.id)))
        ledger.configure(listOf(plan.id),setOf(plan.id))
        ledger.setDay(game, GameDay(shanghai.id,8))
        val run = ledger.scheduledQueue(listOf(plan),listOf(script)).single()
        ledger.checkScheduledDay(run)
        clock = monday
        assertThrows(IllegalStateException::class.java) { ledger.checkScheduledDay(run) }
    }
}
