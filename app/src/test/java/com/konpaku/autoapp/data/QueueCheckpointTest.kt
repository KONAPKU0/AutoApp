package com.konpaku.autoapp.data

import com.konpaku.autoapp.engine.VerifiedProgress
import java.time.Instant
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class QueueCheckpointTest {
    @get:Rule val temp = TemporaryFolder()
    private var now = Instant.parse("2026-09-11T09:00:00Z")
    private var version = 32L
    private val game = Game("example.one","甲")
    private val other = Game("example.two","乙")
    private val boot = Script(game,"启动",listOf(Step("进入")))
    private val task = Script(game,"任务",listOf(Step("等待",Kind.WAIT_TEXT,text="START"),Step("点击")))
    private val last = Script(other,"领取",listOf(Step("最后")))
    private val scripts = listOf(boot,task,last)
    private val a = FlowPlan(game,"第一",launchId=boot.id,parts=listOf(
        FlowPart(task.id,repeatCount=3),FlowPart(task.id,repeatCount=2)))
    private val b = FlowPlan(other,"第二",parts=listOf(FlowPart(last.id)))
    private val plans = listOf(b,a)
    private fun reopen() = DailyLedger(temp.root) { now }
    private val ledger by lazy {
        reopen().apply { configure(listOf(a.id,b.id),setOf(a.id,b.id)) }
    }
    private fun begin(): List<BatchRun> {
        val runs = ledger.planBatch(plans,scripts,BatchMode.REMAINING)
        ledger.beginManaged(runs,plans,scripts,{version},null) { null }
        return runs
    }
    private fun DailyLedger.preview() = recoverQueue(plans,scripts,{version}) { null }

    @Test fun fortnightOfRestartsAtEveryBoundaryDoesNotRepeatOrDropSlots() {
        ledger // Configure once. All further reads come from reopened stores.
        val seen = hashSetOf<String>()
        val expected = listOf(boot to 1,task to 3,task to 2,last to 1)
        repeat(14) {
            var db = reopen()
            var runs = db.planBatch(plans,scripts,BatchMode.REMAINING)
            db.beginManaged(runs,plans,scripts,{version},null) { null }
            for (i in expected.indices) {
                assertEquals(expected.drop(i),runs.flatMap { it.queue })
                assertTrue(seen.add(runs.first().runId))
                db.mark(runs.first(),0,TaskState.RUNNING)
                db.finish(runs.first(),0,true)
                db = reopen()
                if (i == expected.lastIndex) {
                    assertNull(db.snapshot.value.checkpoint)
                } else {
                    val resume = db.preview()
                    assertFalse(resume.blocked)
                    runs = resume.runs
                    db.beginManaged(runs,plans,scripts,{version},resume) { null }
                }
            }
            now = now.plusSeconds(86400)
        }
        assertEquals(56,seen.size)
    }

    @Test fun preparationFailurePreservesTheLaunchAndRemainingOrderUntilExplicitSkip() {
        val runs = begin()
        ledger.mark(runs.first(),0,TaskState.FAILED,"启动失败")
        ledger.closePending(runs,"意外中断",retainQueue=true)
        val restored = reopen()
        assertEquals(runs.flatMap { it.queue },restored.preview().runs.flatMap { it.queue })
        restored.closePending(listOf(runs.first()),"跳过本游戏")
        assertEquals(listOf(last to 1),reopen().preview().runs.single().queue)
    }

    @Test fun preparationFailureAfterLaunchDoesNotLoseFirstRealTask() {
        val run = begin().first()
        ledger.finish(run,0,true)
        val next = ledger.preview()
        ledger.beginManaged(next.runs,plans,scripts,{version},next) { null }
        ledger.mark(next.runs.first(),0,TaskState.FAILED,"启动失败")
        assertEquals(listOf(task to 3,task to 2,last to 1),reopen().preview().runs.flatMap { it.queue })
    }

    @Test fun failedPreparationCannotOverwriteAlreadyVerifiedProgressOnRerun() {
        val initial = ledger.forPlan(b,scripts)
        ledger.finish(initial,0,true)
        val retried = ledger.forPlan(b,scripts)
        ledger.beginBatch(listOf(retried))
        ledger.mark(retried,0,TaskState.FAILED,"启动失败")
        val snapshot = reopen().snapshot.value
        assertEquals(TaskState.VERIFIED,snapshot.record(b,initial.date,b.parts.first())?.state)
        assertEquals(TaskState.FAILED,snapshot.history.last().state)
    }

    @Test fun unrelatedManualFlowLeavesTheQueueUsableButSameGameRequiresReplanning() {
        val runs = begin()
        ledger.closePending(listOf(runs.first()),"前一游戏已结束")
        val interrupted = ledger.preview()
        val unrelated = ledger.forPlan(a,scripts)
        ledger.beginBatch(listOf(unrelated))
        ledger.closePending(listOf(unrelated),"独立运行结束")
        assertEquals(interrupted.ticket,reopen().preview().ticket)
        val overlapping = ledger.forPlan(b,scripts)
        ledger.beginBatch(listOf(overlapping))
        val restored = reopen()
        val saved = requireNotNull(restored.snapshot.value.checkpoint)
        assertEquals(interrupted.ticket.plans,saved.plans)
        assertTrue(saved.manualIntervention)
        assertThrows(IllegalStateException::class.java) { restored.preview() }
        assertThrows(IllegalStateException::class.java) {
            restored.beginManaged(interrupted.runs,plans,scripts,{version},interrupted) { null }
        }
        restored.forgetQueue(saved)
        assertNull(reopen().snapshot.value.checkpoint)
    }

    @Test fun interruptedQueueResumesOnlyUntouchedSlotsInOriginalOrderAndRotatesToken() {
        val first = begin().first()
        ledger.finish(first,0,true)
        ledger.finish(first,1,true)
        val reopened = reopen()
        val preview = reopened.preview()
        assertEquals(listOf(task to 2,last to 1),preview.runs.flatMap { it.queue })
        assertFalse(preview.blocked)
        reopened.beginManaged(preview.runs,plans,scripts,{version},preview) { null }
        assertNotEquals(preview.ticket.runId,reopened.snapshot.value.checkpoint?.runId)
        assertThrows(IllegalStateException::class.java) {
            reopened.beginManaged(preview.runs,plans,scripts,{version},preview) { null }
        }
        reopened.closePending(preview.runs,"结束")
        assertNull(reopen().snapshot.value.checkpoint)
    }

    @Test fun unknownTouchesNeedManualReviewAndVerifiedSlotsDoNotRestart() {
        val first = begin().first()
        ledger.finish(first,0,true)
        ledger.mark(first,1,TaskState.RUNNING)
        val reopened = reopen()
        val preview = reopened.preview()
        assertTrue(preview.blocked)
        assertThrows(IllegalStateException::class.java) {
            reopened.beginManaged(preview.runs,plans,scripts,{version},preview) { null }
        }
        reopened.resolve(requireNotNull(preview.pending),true)
        assertEquals(listOf(task to 2,last to 1),reopened.preview().runs.flatMap { it.queue })
    }

    @Test fun boundaryOnlyMatchesTheFirstUnresolvedSlotAndCanBeConsumedOnce() {
        val first = begin().first()
        ledger.finish(first,0,true)
        ledger.mark(first,1,TaskState.RUNNING)
        ledger.verifiedRound(first,1,1)
        val point = VerifiedProgress(task.id,first.date.toString(),123,"test",2,3,1,true)
        val reopened = reopen()
        val preview = reopened.recoverQueue(plans,scripts,{version}) { point }
        assertEquals(point,preview.boundary)
        assertFalse(preview.blocked)
        assertTrue(reopened.recoverQueue(plans,scripts,{version}) { point.copy(rounds=1) }.blocked)
        assertThrows(IllegalStateException::class.java) {
            reopened.beginManaged(preview.runs,plans,scripts,{version},preview) { point.copy(nonce="old") }
        }
        reopened.beginManaged(preview.runs,plans,scripts,{version},preview) { point }
        val run = preview.runs.first()
        assertThrows(IllegalStateException::class.java) { reopened.mark(run,0,TaskState.RUNNING) }
        val track = BatchProgress(reopened,run,preview.pending)
        track.begin(0,task,3)
        track.end(0,true,"",2,"",true)
        assertEquals(listOf(task to 2,last to 1),reopen().preview().runs.flatMap { it.queue })
    }

    @Test fun changesInvalidateThePreviewBeforeAnyLaunch() {
        begin()
        val restored = reopen()
        val snapshot = restored.preview()
        val edited = scripts.map { if (it == task) it.copy(steps=it.steps.drop(1)) else it }
        val changed = restored.recoverQueue(plans,edited,{version}) { null }
        assertEquals(2,changed.changed.size)
        assertTrue(changed.blocked)
        assertThrows(IllegalStateException::class.java) {
            restored.beginManaged(changed.runs,plans,edited,{version},changed) { null }
        }
        assertThrows(IllegalStateException::class.java) {
            restored.beginManaged(snapshot.runs,plans,edited,{version},snapshot) { null }
        }
        assertThrows(IllegalStateException::class.java) {
            restored.recoverQueue(listOf(a.copy(parts=a.parts.reversed()),b),scripts,{version}) { null }
        }
        version++
        assertThrows(IllegalStateException::class.java) {
            restored.beginManaged(snapshot.runs,plans,scripts,{version},snapshot) { null }
        }
        version--
        now = now.plusSeconds(86400)
        assertThrows(IllegalStateException::class.java) { restored.preview() }
        now = now.minusSeconds(86400)
        restored.configure(listOf(b.id,a.id),setOf(a.id,b.id))
        assertThrows(IllegalStateException::class.java) { restored.preview() }
        restored.forgetQueue(snapshot.ticket)
        assertNull(reopen().snapshot.value.checkpoint)
    }

    @Test fun optionalSkipRemainsExcludedAcrossMultipleInterruptions() {
        val first = begin().first()
        ledger.finish(first,0,true)
        ledger.mark(first,1,TaskState.SKIPPED,lookupOnly=true)
        ledger.mark(first,2,TaskState.RUNNING)
        val restored = reopen()
        val review = requireNotNull(restored.preview().pending)
        restored.resolve(review,false)
        val recovery = restored.preview()
        assertEquals(listOf(task to 2,last to 1),recovery.runs.flatMap { it.queue })
        restored.beginManaged(recovery.runs,plans,scripts,{version},recovery) { null }
        restored.closePending(listOf(recovery.runs.first()),"跳过本游戏")
        assertEquals(listOf(last to 1),reopen().preview().runs.single().queue)
    }

    @Test fun changedUnstartedSlotNeedsApprovalAndDoesNotInvalidateAnEarlierPoint() {
        val run=begin().first()
        ledger.finish(run,0,true)
        ledger.mark(run,1,TaskState.RUNNING)
        val db=reopen()
        val edited=scripts.map { if (it==last) it.copy(name="new") else it }
        val point=VerifiedProgress(task.id,run.date.toString(),1L,"ok",1,3,1,true)
        val preview=db.recoverQueue(plans,edited,{version}) { point }
        assertEquals(point,preview.boundary)
        assertEquals(1,preview.changed.size)
        assertTrue(preview.blocked)
        val approval=preview.copy(acceptChanges=true)
        assertFalse(approval.blocked)
        assertThrows(IllegalStateException::class.java) {
            db.beginManaged(approval.runs,plans,scripts,{version},approval) { point }
        }
        db.beginManaged(approval.runs,plans,edited,{version},approval) { point }
        assertEquals("new",approval.runs.last().items.last().script.name)
    }

    @Test fun completedAndInactiveEditsDoNotBlockLaterUnchangedSlots() {
        val unused=Script(game,"inactive",listOf(Step("extra")))
        val plan=a.copy(parts=a.parts+FlowPart(unused.id,enabled=false))
        val runPlans=listOf(plan,b)
        val runs=ledger.planBatch(runPlans,scripts+unused,BatchMode.REMAINING)
        ledger.beginManaged(runs,runPlans,scripts+unused,{version},null){null}
        ledger.finish(runs.first(),0,true)
        ledger.finish(runs.first(),1,true)
        val refreshed=listOf(boot.copy(name="renamed"),task,last,unused.copy(name="updated"))
        val db=reopen()
        val preview=db.recoverQueue(runPlans,refreshed,{version}) { null }
        assertTrue(preview.changed.isEmpty())
        assertFalse(preview.blocked)
        assertEquals(1,preview.completed.size)
        assertEquals(listOf(task to 2,last to 1),preview.runs.flatMap { it.queue })
        db.beginManaged(preview.runs,runPlans,refreshed,{version},preview) { null }
        val again=reopen().recoverQueue(runPlans,refreshed,{version}) { null }
        assertEquals(preview.completed,again.completed)
    }

    @Test fun changedInterruptedSlotNeverUsesStaleBoundaryOrRetainedRounds() {
        val run=begin().first()
        ledger.finish(run,0,true)
        ledger.mark(run,1,TaskState.RUNNING)
        ledger.verifiedRound(run,1,1)
        val modified=scripts.map { if (it==task) it.copy(name="renamed") else it }
        val db=reopen()
        val preview=db.recoverQueue(plans,modified,{version}) { error("stale checkpoint") }
        assertTrue(preview.currentChanged)
        assertFalse(preview.canRepeatRound)
        assertTrue(preview.copy(acceptChanges=true,restartRound=true).blocked)
        assertEquals(1,preview.pending?.completedRounds)
    }

    @Test fun reviewedRoundPrefixPersistsAcrossRestartsAndRequiresAnExplicitChoice() {
        val run=begin().first()
        ledger.finish(run,0,true)
        ledger.mark(run,1,TaskState.RUNNING)
        ledger.verifiedRound(run,1,2) // gap does not establish an earlier completion
        assertEquals(0,ledger.snapshot.value.record(a,run.date,a.parts[0])?.completedRounds)
        ledger.verifiedRound(run,1,1)
        ledger.updateStep(run,1,2)
        val db=reopen()
        val preview=db.preview()
        assertTrue(preview.blocked)
        assertTrue(preview.canRepeatRound)
        assertEquals(1,preview.pending?.completedRounds)
        assertThrows(IllegalStateException::class.java) {
            db.beginManaged(preview.runs,plans,scripts,{version},preview) { null }
        }
        val checked=preview.copy(restartRound=true)
        db.beginManaged(checked.runs,plans,scripts,{version},checked) { null }
        val continued=checked.runs.first()
        BatchProgress(db,continued,checked.pending).begin(0,task,3)
        db.verifiedRound(continued,0,2)
        val second=reopen().preview()
        assertEquals(2,second.pending?.completedRounds)
        assertTrue(second.blocked)
    }

    @Test fun disabledPendingMayBeOmittedButUnresolvedTaskCannotDisappear() {
        val run=begin().first()
        ledger.finish(run,0,true)
        ledger.mark(run,1,TaskState.RUNNING)
        val db=reopen()
        val disableLast=a.copy(parts=listOf(a.parts.first(),a.parts.last().copy(enabled=false)))
        val point=VerifiedProgress(task.id,run.date.toString(),1L,"ok",1,3,1,true)
        val resume=db.recoverQueue(listOf(disableLast,b),scripts,{version}) { point }
        assertEquals(point,resume.boundary)
        assertEquals(1,resume.omitted.size)
        assertTrue(resume.blocked)
        assertFalse(resume.copy(acceptChanges=true).blocked)
        assertEquals(listOf(task to 3,last to 1),resume.runs.flatMap { it.queue })
        val disableFirst=a.copy(parts=a.parts.drop(1))
        assertThrows(IllegalStateException::class.java) {
            db.recoverQueue(listOf(disableFirst,b),scripts,{version}) { point }
        }
    }
}
