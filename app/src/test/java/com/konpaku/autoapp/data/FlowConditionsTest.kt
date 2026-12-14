package com.konpaku.autoapp.data

import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FlowConditionsTest {
    @get:Rule val root = TemporaryFolder()
    private val game = Game("test.game", "示例甲")
    private val script = Script(game, "日常", listOf(Step("核对", Kind.WAIT_TEXT, text = "首页")))
    private val scripts = listOf(script)
    private val a = FlowPart(script.id, id = "a")
    private val b = FlowPart(script.id, id = "b", requiresId = "a")
    private val c = FlowPart(script.id, id = "c", requiresId = "b")
    private val d = FlowPart(script.id, id = "d")
    private val plan = FlowPlan(game,"任务",parts = listOf(a,b,c,d))
    private val monday = LocalDate.of(2026,12,14)
    private var now = Instant.parse("2026-12-13T20:00:00Z")
    private fun setup(vararg extra: FlowPlan): DailyLedger = DailyLedger(root.root) { now }.apply {
        setDay(game, GameDay("Asia/Tokyo",5))
        val order = listOf(plan.id) + extra.map { it.id }
        configure(order, order.toSet())
    }

    @Test fun oldFlowJsonDefaultsRemainDaily() {
        val old = Json.decodeFromString<FlowPart>("""{"scriptId":"old","id":"a"}""")
        assertTrue((0L..35L).all { old.eligible(monday.plusDays(it)) })
        assertEquals(FlowCalendar(),old.calendar)
        assertEquals("",old.requiresId)
        val saved = plan.copy(parts = listOf(a.copy(calendar = FlowCalendar(
            "2026-12-14","2027-02-15",setOf(1,14),4)),b))
        assertEquals(saved,Json.decodeFromString<FlowPlan>(Json.encodeToString(saved)))
    }

    @Test fun validMonthDaysSkipNonexistentDatesAndUseInclusiveDates() {
        val month = FlowCalendar(monthDays = setOf(29,31))
        assertTrue(month.matches(LocalDate.of(2028,2,29)))
        assertFalse(month.matches(LocalDate.of(2027,2,28)))
        assertFalse(month.matches(LocalDate.of(2027,4,30)))
        assertTrue(month.matches(LocalDate.of(2027,5,31)))
        val window = FlowCalendar("2026-12-14","2026-12-18",interval = 2)
        assertEquals(listOf(0L,2L,4L),(-4L..10L).filter { window.matches(monday.plusDays(it)) })
        assertEquals(setOf(1,15,31),parseMonthDays("1，15、31, 1"))
        assertEquals(emptySet<Int>(),parseMonthDays(" "))
        assertNull(parseMonthDays("1，32"))
    }

    @Test fun invalidDatesAndForwardDependenciesAreRejectedAtSave() {
        val invalid = listOf(FlowCalendar("2026-02-29"),FlowCalendar(end = "bad"),
            FlowCalendar("2026-12-14","2026-12-13"), FlowCalendar(monthDays = setOf(0)),
            FlowCalendar(monthDays = setOf(32)),FlowCalendar(interval = 0),FlowCalendar(interval = 2))
        for (calendar in invalid) assertNotNull(plan.copy(parts = listOf(a.copy(calendar = calendar))).problem(scripts))
        for (parts in listOf(listOf(b,a), listOf(a.copy(requiresId = a.id)),listOf(a,c)))
            assertNotNull(plan.copy(parts = parts).problem(scripts))
    }

    @Test fun dateFilteringAndDisabledParentCascadeAcrossNestedConditions() {
        val limited = a.copy(days = setOf(1),calendar=FlowCalendar("2026-12-14", monthDays=setOf(14,21,28),interval=2))
        val conditional = plan.copy(parts = listOf(limited,b,c,d))
        assertEquals(4,conditional.todaysParts(monday).size)
        assertEquals(listOf(d),conditional.todaysParts(monday.plusWeeks(1)))
        assertEquals(4,conditional.todaysParts(monday.plusWeeks(2)).size)
        assertEquals(listOf(d),conditional.todaysParts(monday.plusDays(2)))
        assertEquals(listOf(d),plan.copy(parts=listOf(a.copy(enabled = false),b,c,d)).todaysParts(monday))
    }

    @Test fun manualBatchAndPreviewMatchAtGameReset() {
        val ledger = setup()
        val event = plan.copy(parts = listOf(a.copy(calendar = FlowCalendar("2026-12-14","2026-12-14")),b))
        fun compare(count: Int) {
            val date = ledger.dateFor(game)
            val batched = ledger.planBatch(listOf(event),scripts,BatchMode.REMAINING)
            assertEquals(count,event.todaysParts(date).size)
            assertEquals(event.queue(scripts,date),ledger.forPlan(event,scripts).queue)
            assertEquals(event.queue(scripts,date),batched.flatMap { it.queue })
        }
        compare(2)
        now = now.minusMillis(1)
        compare(0)
        now = now.plusMillis(86_400_001L)
        compare(0)
    }

    @Test fun failedParentSkipsChildrenWithoutBlockingIndependentTasks() {
        val ledger = setup()
        val run = ledger.forPlan(plan,scripts)
        ledger.beginBatch(listOf(run))
        val p = BatchProgress(ledger,run)
        p.begin(0,script,1)
        p.end(0,false,"未识别目标",2,"",false)
        assertFalse(p.mayBegin(1))
        assertFalse(p.mayBegin(2))
        assertTrue(p.mayBegin(3))
        assertEquals(2,p.blocked)
        assertEquals(2,ledger.snapshot.value.history.count { it.state == TaskState.SKIPPED })
        assertEquals(listOf(a),ledger.planBatch(listOf(plan),scripts,BatchMode.FAILED).single().items.map { it.part })
        assertEquals(plan.parts,ledger.planBatch(listOf(plan),scripts,BatchMode.REMAINING).single().items.map { it.part })
    }

    @Test fun continuingAcceptsDayEvidenceButRerunningDemandsFreshSuccess() {
        val ledger = setup()
        val first = ledger.forPlan(plan,scripts)
        ledger.finish(first,0,true)
        val retry = ledger.planBatch(listOf(plan),scripts,BatchMode.REMAINING).single()
        assertEquals(b,retry.items.first().part)
        assertTrue(BatchProgress(ledger,retry).mayBegin(0))
        val all = ledger.forPlan(plan,scripts)
        val q = BatchProgress(ledger,all)
        assertFalse(q.mayBegin(1))
        q.begin(0,script,1)
        q.end(0,true,"",1,"",false)
        assertTrue(q.mayBegin(1))
        q.begin(1,script,1)
        q.end(1,false,"结果不明确",3,"",true)
        assertFalse(q.mayBegin(2))
        assertEquals(TaskState.REVIEW,ledger.snapshot.value.record(plan,all.date,b)?.state)
    }

    @Test fun failureOnlyNeverRunsAnUnconfirmedOrUnscheduledParent() {
        val ledger = setup()
        val run = ledger.forPlan(plan,scripts)
        ledger.mark(run,1,TaskState.FAILED)
        assertTrue(ledger.planBatch(listOf(plan),scripts,BatchMode.FAILED).isEmpty())
        ledger.finish(run,0,true)
        val retry = ledger.planBatch(listOf(plan),scripts,BatchMode.FAILED).single()
        assertEquals(listOf(b),retry.items.map { it.part })
        assertTrue(BatchProgress(ledger,retry).mayBegin(0))
    }

    @Test fun changedBatchSelectionCannotSneakPastConfirmationAndUntouchedTasksRemainPending() {
        val secondGame = Game("other","游戏二")
        val another = script.copy(game=secondGame,id="second")
        val second = FlowPlan(secondGame,"活动",parts=listOf(FlowPart(another.id)))
        val ledger = setup(second)
        val flows = listOf(plan,second)
        val both = scripts + another
        val runs = ledger.planBatch(flows,both,BatchMode.ALL)
        ledger.validate(runs,flows,both,managed=true)
        ledger.configure(listOf(second.id,plan.id),setOf(plan.id,second.id))
        assertThrows(IllegalStateException::class.java) { ledger.validate(runs,flows,both,managed=true) }
        ledger.beginBatch(runs)
        ledger.finish(runs.first(),0,true)
        ledger.closePending(listOf(runs.first()),"维护")
        val firstHistory = ledger.snapshot.value.history
        assertEquals(3,firstHistory.count { it.state == TaskState.SKIPPED })
        assertEquals(1,firstHistory.count { it.state == TaskState.PENDING })
        ledger.closePending(runs,"停止")
        assertEquals(4,ledger.snapshot.value.history.count { it.state == TaskState.SKIPPED })
        assertEquals(1,ledger.snapshot.value.records.size)
        assertEquals(4,ledger.planBatch(flows,both,BatchMode.REMAINING).sumOf { it.items.size })
    }
}
