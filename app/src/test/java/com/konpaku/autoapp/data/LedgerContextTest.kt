package com.konpaku.autoapp.data

import com.konpaku.autoapp.ui.todayBoard
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LedgerContextTest {
    @get:Rule val temp = TemporaryFolder()
    private val game = Game("example.context","示例")
    private val stage = Step("目标",Kind.WAIT_TEXT,text="A",parameter="关卡")
    private val task = Script(game,"任务",listOf(stage))
    private val changed = task.copy(steps=listOf(stage.copy(text="B")))
    private val other = Script(game,"入口",listOf(Step("打开")))
    private val part = FlowPart(task.id)
    private val flow = FlowPlan(game,"每日",parts=listOf(part))
    private val monday = LocalDate.parse("2026-05-04")
    private var now = Instant.parse("2026-05-04T12:00:00Z")
    private fun fresh() = DailyLedger(temp.newFolder()) { now }.apply {
        configure(listOf(flow.id),setOf(flow.id))
        setDay(game,GameDay("UTC",4))
    }
    private fun DailyLedger.remaining(plan:FlowPlan=flow, source:Script=task, wake:BranchWake?=null) =
        planBatch(listOf(plan),listOf(source,other),BatchMode.REMAINING,listOfNotNull(wake))
    private fun DailyLedger.finishAt(plan:FlowPlan=flow, source:Script=task, action:BranchAction?=null,
                                     partial:Boolean=false):TaskRecord {
        val run = remaining(plan,source).single()
        beginManaged(listOf(run),listOf(plan),listOf(source,other),{ 1L },null){ null }
        val progress = BatchProgress(this,run)
        run.items.forEachIndexed { i, item ->
            progress.begin(i,item.script,item.rounds)
            if (partial && item.part != null) verifiedRound(run,i,1)
            val result = action?.takeIf { item.part!=null }?.let {
                BranchReport(BranchExit(it,10),"条件未满足")
            }
            progress.end(i,result==null,result?.reason.orEmpty(),2,"",true,branch=result)
        }
        return requireNotNull(snapshot.value.record(plan,run.date,plan.parts.last(),source))
    }

    @Test fun inactiveInvalidInputsDoNotStopAnUnrelatedTaskOrEnableItsDependent() {
        val required = task.copy(steps=listOf(stage.copy(parameterRequired=true)))
        val choices = listOf(part.copy(enabled=false),part.copy(days=setOf(7)),
            part.copy(calendar=FlowCalendar(end="2026-05-03")))
        val dependent = FlowPart(task.id,requiresId=part.id)
        val active = FlowPart(other.id)
        for (ignored in choices) {
            val plan = flow.copy(parts=listOf(ignored,dependent,active))
            val scripts = listOf(required,other)
            assertNotNull(plan.problem(scripts))
            assertNull(plan.problem(scripts,monday))
            assertEquals(listOf(other to 1),plan.queue(scripts,monday))
            assertEquals(listOf(active),fresh().remaining(plan,required).single().items.map{ it.part })
            assertNotNull(plan.copy(parts=listOf(ignored,active.copy(requiresId="invalid"))).problem(scripts,monday))
        }
        val weekend = flow.copy(parts=listOf(part.copy(days=setOf(7)),active))
        assertNotNull(weekend.problem(listOf(required,other),monday.plusDays(6)))
    }

    @Test fun explicitAndDefaultTargetsHaveIndependentProgressAndSurviveSwitchingBack() {
        for (action in listOf(null,BranchAction.TODAY,BranchAction.DELAY)) {
            for (explicit in listOf(false,true)) {
                val db = fresh()
                val original = db.finishAt(action=action)
                val equal = flow.copy(parts=listOf(part.copy(arguments=mapOf("关卡" to "A"))))
                assertTrue(db.remaining(equal).isEmpty())
                val next = if (explicit) flow.copy(parts=listOf(part.copy(arguments=mapOf("关卡" to "B")))) else flow
                val source = if (explicit) task else changed
                val board = todayBoard(db.snapshot.value,listOf(next),listOf(source),now)
                assertTrue(board.matches(db.remaining(next,source)))
                assertEquals(0,board.verified)
                assertEquals(0,board.waiting)
                db.finishAt(next,source)
                assertEquals(original,db.snapshot.value.record(flow,monday,part,task))
                assertTrue(db.remaining().isEmpty())
                assertTrue(db.remaining(next,source).isEmpty())
                assertEquals(2,db.snapshot.value.records.size)
            }
        }
    }

    @Test fun recheckAcceptsRenameButNeverTargetsChangedDefaultOrChangedFollower() {
        val db = fresh()
        val child = FlowPart(other.id,requiresId=part.id)
        val plan = flow.copy(parts=listOf(part,child))
        val original = db.remaining(plan).single()
        val wake = db.finishAt(action=BranchAction.DELAY).wake()!!.includeChildren(original,false)
        now=now.plusSeconds(601)
        val renamed = task.copy(name="新名称",steps=listOf(stage.copy(name="新步骤名")))
        assertEquals(2,db.remaining(plan,renamed,wake).single().items.size)
        assertTrue(db.remaining(plan,changed,wake).isEmpty())
        val newChild = other.copy(steps=listOf(stage))
        val limited=db.planBatch(listOf(plan),listOf(task,newChild),BatchMode.REMAINING,listOf(wake))
        assertEquals(listOf(part),limited.single().items.map { it.part })
        now=now.plusSeconds(86400)
        assertTrue(db.remaining(plan,renamed,wake).isEmpty())
    }

    @Test fun delayedPreparationFailurePreservesConfirmedRoundsWithAndWithoutASeparateLaunch() {
        for (launch in listOf("",other.id)) {
            val plan = flow.copy(launchId=launch,parts=listOf(part.copy(repeatCount=3)))
            val db = fresh()
            val original = db.finishAt(plan,action=BranchAction.DELAY,partial=true)
            assertEquals(1,original.completedRounds)
            now=now.plusSeconds(610)
            val check = db.remaining(plan,wake=original.wake())
            db.beginManaged(check,listOf(plan),listOf(task,other),{ 1L },null){ null }
            db.mark(check.single(),0,TaskState.FAILED,"启动失败")
            db.closePending(check,"未启动")
            assertTrue(db.snapshot.value.history.any { it.state==TaskState.FAILED })
            val round = db.remaining(plan,task.copy(name="改名")).single()
            val progress = BatchProgress(db,round)
            if (launch.isNotEmpty()) {
                progress.begin(0,other,1)
                progress.end(0,true,"",1,"",true)
            }
            val index=round.items.lastIndex
            progress.begin(index,round.items[index].script,3)
            assertEquals(1,db.snapshot.value.record(plan,round.date,plan.parts.single(),task)?.completedRounds)
            db.verifiedRound(round,index,2)
            assertEquals(2,db.snapshot.value.record(plan,round.date,plan.parts.single(),task)?.completedRounds)
            now=now.plusSeconds(86400)
            assertTrue(db.remaining(plan,wake=original.wake()).isEmpty())
            assertNull(db.snapshot.value.record(plan,db.dateFor(game),plan.parts.single(),task))
        }
    }

    @Test fun missingDefaultsFromOlderConfirmedRecordsOnlyRequireReviewIfUnproven() {
        val db = fresh()
        val legacy = db.finishAt().copy(effectiveInputs=null,slotVersion=slotSnapshot(part,task).digest)
        val old = db.snapshot.value.copy(records=listOf(legacy))
        assertTrue(old.prepare(listOf(flow),listOf(task),BatchMode.REMAINING,now).isEmpty())
        val explicit = flow.copy(parts=listOf(part.copy(arguments=mapOf("关卡" to "A"))))
        assertTrue(old.prepare(listOf(explicit),listOf(task.copy(name="新标题")),BatchMode.REMAINING,now).isEmpty())
        val otherTarget = flow.copy(parts=listOf(part.copy(arguments=mapOf("关卡" to "B"))))
        assertEquals(1,old.prepare(listOf(otherTarget),listOf(task),BatchMode.REMAINING,now).size)
        val explicitLegacy = legacy.copy(positionArguments=explicit.parts.single().arguments,
            slotVersion=slotSnapshot(explicit.parts.single(),task).digest)
        assertTrue(old.copy(records=listOf(explicitLegacy)).prepare(listOf(flow),listOf(task),BatchMode.REMAINING,now).isEmpty())
        assertEquals(TaskState.REVIEW,old.record(flow,monday,part,changed)?.state)
        assertThrows(IllegalStateException::class.java) {
            old.prepare(listOf(flow),listOf(changed),BatchMode.REMAINING,now)
        }
    }

    @Test fun todaySelectionCannotAuthorizeChangedDefaults() {
        val db = fresh()
        val board = todayBoard(db.snapshot.value,listOf(flow),listOf(task),now)
        assertTrue(board.matches(db.remaining()))
        assertFalse(board.matches(db.remaining(source=changed)))
    }
}
