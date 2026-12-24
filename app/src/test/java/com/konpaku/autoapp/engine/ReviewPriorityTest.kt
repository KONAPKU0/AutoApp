package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Test

class ReviewPriorityTest {
    private val tap = Step("打开", Kind.TAP_TEXT, text = "Open", outcome = Outcome("Menu"))
    private val script = Script(Game("sample.local","Demo"), "示例", List(6) { tap })
    private fun row(i: Int, repeat: RepeatEvidence? = null) =
        ReviewItem(i, ReviewStatus.MATCHED, "本地通过", repeat = repeat)

    @Test fun rankByEvidenceNotByIndexAndCombineMultipleReasons() {
        val rows = listOf(
            row(0, RepeatEvidence(0, 0)), row(1, RepeatEvidence(2,1)),
            row(2, RepeatEvidence(2,1,true)), ReviewItem(3, ReviewStatus.PROBLEM,"目标不匹配"),
            row(4).copy(configuration = listOf(HealthIssue(4, "素材不存在", true))),
            ReviewItem(5,ReviewStatus.PROBLEM,"完成检查不匹配"),
        )
        val queue = script.reviewPriorities(rows, StepAddress(5))
        assertEquals(listOf(5,4,3,2,1), queue.map { it.at.index })
        assertEquals(RepairReason.INTERRUPTED, queue.first().reason)
        assertTrue("完成检查不匹配" in queue.first().details)
        assertEquals(RepairReason.SHIFTED, queue[3].reason)
        assertEquals(queue[0], queue.nextPriority(null))
        assertEquals(queue[1], queue.nextPriority(queue[0].at))
        assertEquals(queue[0], queue.nextPriority(queue.last().at))
        assertEquals(queue[0], queue.nextPriority(StepAddress(90)))
    }

    @Test fun disabledStepsIntentionalOptOutAndSelfOnlyAreNotFailures() {
        val sample = script.copy(steps = listOf(tap.copy(enabled=false), tap.copy(verifyResult=false), tap))
        val rows = listOf(ReviewItem(0, ReviewStatus.PROBLEM, "失效"),
            ReviewItem(1, ReviewStatus.INCOMPLETE,"已关闭完成检查"),
            row(2,RepeatEvidence(0,0)).copy(status = ReviewStatus.INCOMPLETE))
        val queue = sample.reviewPriorities(rows, StepAddress(0))
        assertTrue(queue.isEmpty())
        assertNull(queue.nextPriority(null))
    }

    @Test fun navigateToConcreteChildAndNeverMistakeTheParentForASecondFailure() {
        val root = StepAddress(0)
        val child = StepAddress(0, root, false)
        val sample = script.copy(steps = listOf(Step("分支",Kind.IF,yes=listOf(tap),no=listOf(tap))))
        val problem = ReviewItem(0,ReviewStatus.PROBLEM,"未匹配")
        val parent = row(0).copy(status = ReviewStatus.PROBLEM,
            children = listOf(ChildReview(true,row(0)), ChildReview(false,problem)),
            configuration = listOf(HealthIssue(0,"缺少模板",true,child)))
        val entry = sample.reviewPriorities(listOf(parent), null).single()
        assertEquals(child, entry.at)
        assertEquals(RepairReason.BLOCKED, entry.reason)
        assertEquals(listOf("缺少模板","未匹配"), entry.details)
    }

    @Test fun preserveBorrowedWaitAndSurfaceMissingChecksAndDeferredHints() {
        val sample = script.copy(steps = listOf(tap.copy(outcome=null), Step("等待",Kind.WAIT_TEXT,text="Menu"),
            tap.copy(reviewHint=ReviewHint("复核目标")), tap.copy(outcome=null)))
        val queue = sample.reviewPriorities(List(4) { row(it) },null)
        assertEquals(listOf(3,2),queue.map { it.at.index })
        assertEquals(listOf(RepairReason.RESULT, RepairReason.DEFERRED),queue.map { it.reason })
    }

    @Test fun rejectStaleForeignOrSupersededInterruptions() {
        val record = TaskRecord("s","day",script.game.pkg,"Demo","","","",script.id,script.name,
            1,TaskState.FAILED,100,100,2,"超时")
        assertEquals(StepAddress(1),script.interruptedStep(record,90,"101\t已暂停 · 超时"))
        assertNull(script.interruptedStep(record,101,null))
        assertNull(script.interruptedStep(record,0,null))
        assertNull(script.interruptedStep(record,90,"102\t已完成"))
        assertNull(script.interruptedStep(record.copy(pkg="other"),90,null))
        assertNull(script.interruptedStep(record.copy(scriptId="old"),90,null))
        assertNull(script.interruptedStep(record.copy(step=0),90,null))
        assertNull(script.interruptedStep(record.copy(step=7),90,null))
        assertNull(script.interruptedStep(record.copy(state=TaskState.VERIFIED),90,null))
    }
}
