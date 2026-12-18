package com.konpaku.autoapp.data

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BatchProgressTest {
    @get:Rule val root = TemporaryFolder()
    private val game = Game("test.game", "测试")
    private val script = Script(game,"一键领取", listOf(Step("检查结果",Kind.WAIT_TEXT,text="已领取")))
    private val plan = FlowPlan(game,"每日",parts=List(3) { FlowPart(script.id) })

    @Test fun distinguishVerifiedUntouchedFailureAndReview() {
        val ledger = DailyLedger(root.root)
        val run = ledger.forPlan(plan,listOf(script))
        ledger.beginBatch(listOf(run))
        val p = BatchProgress(ledger,run)
        repeat(3) { i ->
            p.begin(i,script,1)
            p.step(1)
            p.end(i,i==0,if(i==1) "目标超时" else "",1,"",i!=1)
        }
        val saved = DailyLedger(root.root).snapshot.value
        assertEquals(listOf(TaskState.VERIFIED,TaskState.FAILED,TaskState.REVIEW), saved.records.map { it.state })
        assertEquals(1, p.verified)
        assertEquals(1, p.review)
        assertEquals(1, p.failed)
        assertThrows(IllegalStateException::class.java) { ledger.forPlan(plan,listOf(script)) }
    }

    @Test fun lookupSkipBlocksOnlyDependentTasksAndRemainsRetryable() {
        val ledger=DailyLedger(root.root)
        val parts=plan.parts.toMutableList()
        parts[1]=parts[1].copy(requiresId=parts[0].id)
        val flow=plan.copy(parts=parts)
        val run=ledger.forPlan(flow,listOf(script))
        ledger.beginBatch(listOf(run))
        val progress=BatchProgress(ledger,run)
        progress.begin(0,script,1)
        progress.end(0,false,"入口未出现",1,"",false,skippedByRule=true)
        assertFalse(progress.mayBegin(1))
        assertTrue(progress.mayBegin(2))
        assertEquals(1,progress.skipped)
        assertEquals(1,progress.blocked)
        assertEquals(0,progress.failed)
        val reopened=DailyLedger(root.root)
        val saved=reopened.snapshot.value.record(flow,run.date,parts[0])
        assertEquals(TaskState.SKIPPED,saved?.state)
        assertEquals("入口未出现",saved?.reason)
        assertTrue(reopened.forPlan(flow,listOf(script)).items.any { it.part?.id==parts[0].id })
    }

    @Test fun skipAfterRealActionStillRequiresReview() {
        val ledger=DailyLedger(root.root)
        val run=ledger.forPlan(plan,listOf(script))
        val progress=BatchProgress(ledger,run)
        progress.begin(0,script,1)
        progress.end(0,false,"活动入口未出现",2,"",true,skippedByRule=true)
        assertEquals(TaskState.REVIEW,ledger.snapshot.value.records.single().state)
        assertEquals(1,progress.review)
        assertEquals(0,progress.verified)
    }

    @Test fun interruptedObservationCannotRepeatUntilManuallyResolved() {
        val ledger=DailyLedger(root.root)
        val run=ledger.forPlan(plan,listOf(script))
        val p=BatchProgress(ledger,run)
        p.begin(0,script,1)
        p.step(1)
        p.interrupted("停止","failure-1.jpg")
        val item=ledger.snapshot.value.records.single()
        assertEquals(TaskState.REVIEW,item.state)
        assertEquals(1,item.step)
        assertEquals("failure-1.jpg",item.failureImage)
        ledger.resolve(item,true)
        assertEquals(TaskState.VERIFIED,ledger.snapshot.value.records.single().state)
    }
}
