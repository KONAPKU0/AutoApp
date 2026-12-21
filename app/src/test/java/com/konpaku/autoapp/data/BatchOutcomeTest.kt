package com.konpaku.autoapp.data

import java.time.Instant
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BatchOutcomeTest {
    @get:Rule val temp = TemporaryFolder()
    private val game = Game("example.one","Demo")
    private val scripts = (0..3).map { Script(game,"Task $it",listOf(Step("Read",Kind.WAIT_TEXT,text="Entry"))) }
    private val plan = FlowPlan(game,"Today",parts=scripts.map { FlowPart(it.id) })
    private val now = Instant.parse("2026-06-10T12:00:00Z")
    private val ledger by lazy {
        DailyLedger(temp.root) { now }.apply { configure(listOf(plan.id),setOf(plan.id)) }
    }
    private fun queue() = ledger.planBatch(listOf(plan),scripts,BatchMode.REMAINING).single()

    @Test fun completionCategoriesSurviveRestartAndOnlyMissingItemsCanRunAgain() {
        val run = queue()
        ledger.beginBatch(listOf(run))
        val progress = BatchProgress(ledger,run)
        for (i in scripts.indices) {
            progress.begin(i,scripts[i],1)
            progress.end(i,i != 3,if (i == 3) "未找到可选入口" else "",1,"",acted=i < 2,
                skippedByRule=i == 3,helped=i == 1,satisfiedByCondition=i == 2,optionalSteps=if (i == 0) 2 else 0)
        }
        val rows = DailyLedger(temp.root) { now }.snapshot.value.history
        assertEquals(listOf(TaskDetail.AUTOMATIC,TaskDetail.ASSISTED,TaskDetail.CONDITION,TaskDetail.OPTIONAL),
            rows.map { it.detail })
        assertEquals("自动完成 1 · 人工协助 1 · 条件已满足 1",rows.completionSummary())
        assertEquals(2,rows.first().optionalSteps)
        assertEquals("超时跳过",rows.last().outcomeText("跳过"))
        assertEquals(scripts.last(),queue().items.single().script)
    }

    @Test fun missingHomeEntryIsFailedNeverVerifiedAndUnstartedTasksStayPending() {
        val stale = queue()
        assertFalse(stale.deferFromHome)
        ledger.setDay(game,GameDay(deferFromHome=true))
        assertTrue(runCatching { ledger.validate(listOf(stale),listOf(plan),scripts,true) }.isFailure)
        val run = queue()
        assertTrue(run.deferFromHome)
        ledger.beginBatch(listOf(run))
        val progress = BatchProgress(ledger,run)
        progress.begin(0,scripts.first(),1)
        progress.interrupted("入口未出现","",safeFailure=true,homeMiss=true)
        ledger.closePending(listOf(run),"本游戏剩余任务暂缓")
        assertTrue(progress.deferred)
        val state = ledger.snapshot.value
        assertEquals(TaskState.FAILED,state.records.single().state)
        assertEquals(TaskDetail.HOME_MISS,state.records.single().detail)
        assertEquals(3,state.history.count { it.state == TaskState.SKIPPED })
        assertEquals(scripts,queue().items.map { it.script })
    }

    @Test fun uncertainInputDoesNotBecomeARecoverableHomeMiss() {
        ledger.setDay(game,GameDay(deferFromHome=true))
        val run = queue()
        val progress = BatchProgress(ledger,run)
        progress.begin(0,scripts.first(),1)
        progress.interrupted("已发送","",safeFailure=false,homeMiss=true)
        val pending = ledger.snapshot.value.records.single()
        assertEquals(TaskState.REVIEW,pending.state)
        assertFalse(progress.deferred)
        assertTrue(runCatching { queue() }.isFailure)
        ledger.resolve(pending,true)
        assertEquals(TaskDetail.ASSISTED,ledger.snapshot.value.records.single().detail)
        assertEquals(TaskState.REVIEW,ledger.snapshot.value.history.single().state)
        assertEquals(scripts.drop(1),queue().items.map { it.script })
    }
}
