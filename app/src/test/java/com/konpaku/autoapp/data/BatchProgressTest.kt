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
