package com.konpaku.autoapp.data

import com.konpaku.autoapp.engine.ProgressJournal
import com.konpaku.autoapp.engine.RepairSession
import com.konpaku.autoapp.engine.checkScript
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class ParametersTest {
    @get:Rule val files = TemporaryFolder()
    private val game = Game("sample.parameters","示例")
    private val item = Step("选择",Kind.TAP_TEXT,text="甲",parameter="目标",image="word.png",
        before="before.png",outcome=Outcome("下一页"))
    private val loop = Step("重复",Kind.LOOP,parameter="次数",yes=listOf(item))
    private val source = Script(game,"示例操作",listOf(loop))
    private val first = FlowPart(source.id,arguments=mapOf("目标" to "乙","次数" to "2"))
    private val second = FlowPart(source.id,arguments=mapOf("目标" to "丙","次数" to "4"))
    private val plan = FlowPlan(game,"流程",parts=listOf(first,second))
    private val scripts = listOf(source)
    private val now = Instant.parse("2026-02-15T12:00:00Z")

    @Test fun manualAndScheduledFlowsInstantiateIndependentSnapshots() {
        val ledger = DailyLedger(files.root) { now }
        ledger.configure(listOf(plan.id),setOf(plan.id))
        val manual = ledger.forPlan(plan,scripts)
        val scheduled = ledger.scheduledQueue(listOf(plan),scripts).single()
        assertEquals(manual.queue,scheduled.queue)
        assertEquals(plan.queue(scripts),scheduled.queue)
        ledger.validate(listOf(scheduled),listOf(plan),scripts,true)
        assertEquals(listOf(2,4),scheduled.queue.map { it.first.steps.single().count })
        assertEquals(listOf("乙","丙"),scheduled.queue.map { it.first.steps.single().yes.single().text })
        assertEquals(listOf(first.id,second.id),scheduled.queue.map { it.first.runtimeSlot })
        for ((script,rounds) in scheduled.queue) {
            assertEquals(source.id,script.id)
            checkScript(script,rounds,null)
            val target = script.steps.single().yes.single()
            assertEquals("before.png",target.before)
            assertEquals("",target.image)
            assertEquals(item.outcome,target.outcome)
        }
        assertEquals("word.png",source.steps.single().yes.single().image)
        assertSame(source,source.bindArguments(emptyMap(),"@manual"))
    }

    @Test fun unknownBlankRequiredOutOfRangeAndConflictingAliasesAreReported() {
        val required = source.copy(steps=listOf(item.copy(parameterRequired=true)))
        assertNotNull(required.parameterProblem(emptyMap()))
        assertNull(required.parameterProblem(mapOf("目标" to "変更")))
        for (args in listOf(mapOf("目标" to " "),mapOf("旧参数" to "2"),mapOf("次数" to "0"),
                mapOf("次数" to "1000"),mapOf("次数" to "x"),mapOf("目标" to "A|"))) {
            val bad = plan.copy(parts=listOf(first.copy(arguments=args)))
            assertNotNull(bad.problem(scripts))
            assertThrows(IllegalArgumentException::class.java) { bad.queue(scripts) }
        }
        assertNotNull(source.copy(steps=listOf(loop.copy(parameter="目标"))).parameterProblem(emptyMap()))
        assertNotNull(source.copy(steps=listOf(loop.copy(demonstratedWidth=1))).parameterProblem(emptyMap()))
    }

    @Test fun sharedOperationsAndOtherBranchesAreResolvedRecursively() {
        val linked = loop.copy(sharedGroup=SharedGroup("sample","a".repeat(64)))
        val check = Step("分支",Kind.IF,text="A",otherwiseText="B",yes=listOf(item),no=listOf(linked))
        val template = source.copy(steps=listOf(check))
        val actual = first.bind(template).steps.single()
        assertEquals("乙",actual.yes.single().text)
        assertEquals("乙",actual.no.single().yes.single().text)
        assertEquals(linked.sharedGroup,actual.no.single().sharedGroup)
        assertEquals(2,actual.no.single().count)
        assertEquals("甲",template.steps.single().no.single().yes.single().text)
    }

    @Test fun slotOverridesCannotReplaceTemplatesOrLeakRepairs() {
        val store = Store(files.root)
        store.save(source)
        store.saveFlow(plan)
        assertEquals(plan,store.flows().single())
        val one = first.bind(source)
        val two = second.bind(source)
        assertThrows(IllegalArgumentException::class.java) { store.save(one) }
        assertEquals(source,store.scripts().single())
        val session = RepairSession()
        session.saved(one,one.copy(name="仅本处"))
        assertSame(two,session.baseline(two))
        assertSame(source,session.baseline(source))
    }

    @Test fun replacingArgumentsNeverReusesAnEarlierSuccessOrDropsAnUnresolvedAttempt() {
        val ledger = DailyLedger(files.root) { now }
        ledger.configure(listOf(plan.id),setOf(plan.id))
        val single = plan.copy(parts=listOf(first))
        val original = ledger.forPlan(single,scripts)
        ledger.mark(original,0,TaskState.RUNNING)
        ledger.finish(original,0,true,"")
        val moved = first.copy(arguments=second.arguments)
        val updated = plan.copy(parts=listOf(moved))
        assertNull(ledger.snapshot.value.record(updated,original.date,moved,source))
        assertEquals(TaskState.VERIFIED,ledger.snapshot.value.records.single().state)
        val retried = ledger.forPlan(updated,scripts)
        ledger.mark(retried,0,TaskState.RUNNING)
        ledger.finish(retried,0,false,"尚未确认")
        val previous = requireNotNull(ledger.snapshot.value.record(single,original.date,first))
        assertEquals(TaskState.REVIEW,previous.state)
        assertTrue("尚未确认" in previous.reason)
        assertEquals(second.arguments,previous.positionArguments)
        assertEquals(2,ledger.snapshot.value.records.size)
        assertThrows(IllegalStateException::class.java) { ledger.forPlan(single,scripts) }
        ledger.resolve(previous,false)
        assertEquals(TaskState.VERIFIED,ledger.snapshot.value.record(single,original.date,first,source)?.state)
        assertEquals(TaskState.PENDING,ledger.snapshot.value.record(updated,original.date,moved,source)?.state)
    }

    @Test fun checkpointBoundToPositionAndValuesEvenWithSameScriptAndAssetId() {
        val template = source.copy(steps=listOf(Step("观察",Kind.WAIT_TEXT,text="HOME"),
            Step("打开",Kind.TAP_TEXT,text="Mail",parameter="入口",outcome=Outcome("Inbox"))))
        val store = Store(files.root)
        store.save(template)
        val journal = ProgressJournal(store) { "2026-02-15" }
        val part = FlowPart(template.id,arguments=mapOf("入口" to "Tasks"))
        val bound = part.bind(template)
        journal.save(bound,1,1,1,true)
        assertNotNull(journal.read(part.bind(template)))
        assertNull(journal.read(template))
        assertNull(journal.read(part.copy(id="second").bind(template)))
        assertNull(journal.read(part.copy(arguments=mapOf("入口" to "Other")).bind(template)))
    }
}
