package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InsertionPointTest {
    @get:Rule val folder = TemporaryFolder()
    private val game = Game("example.insertion","测试")
    private val prior = Step("观察",Kind.WAIT_TEXT,text="HOME")
    private val step = Step("进入邮件",Kind.TAP_TEXT,text="MAIL",outcome=Outcome("Inbox"))
    private val tap = Step("关闭",Kind.TAP_TEXT,text="Close",before="before.png")
    private val original = Script(game,"样例",listOf(prior,step))
    private val clip = Script(game,"补录",listOf(tap))
    private val point = requireNotNull(InsertionPoint.at(original,step,1,2,false))

    @Test fun queueBookmarkRequiresUniqueUnresolvedUnchangedTask() {
        val part = FlowPart(original.id, repeatCount = 2)
        val plan = FlowPlan(game,"流程",parts=listOf(part))
        val saved = VerifiedProgress(original.id,"2026-12-16",1,"test",1,2,1,true)
        val task = TaskRecord("run",saved.date,game.pkg,game.name,plan.id,plan.name,part.id,
            original.id,original.name,2,TaskState.REVIEW,100,200)
        fun lookup(vararg rows: TaskRecord) = saved.queueRecord(original, LedgerSnapshot(records=rows.toList()),listOf(plan))
        assertEquals(task,lookup(task))
        assertNull(lookup(task.copy(state=TaskState.VERIFIED)))
        assertNull(lookup(task.copy(state=TaskState.PENDING)))
        assertNull(lookup(task.copy(partId="removed")))
        assertNull(lookup(task,task.copy(runId="other")))
        assertNull(lookup(task.copy(rounds=1)))
    }

    @Test fun offersOnlyExactUndispatchedTopLevelTargets() {
        assertNull(InsertionPoint.at(original,step,1,2,true))
        assertNull(InsertionPoint.at(original,step.copy(),1,2,false))
        assertNull(InsertionPoint.at(original,step,0,2,false))
        for (other in listOf(step.copy(kind=Kind.IF),step.copy(enabled=false),
            step.copy(text="Loading"),step.copy(lostJump=true))) {
            assertNull(InsertionPoint.at(original.copy(steps=listOf(other)),other,0,1,false))
        }
    }

    @Test fun nestedRepairChangesOnlyThePausedBranch() {
        val loop=Step("重复",Kind.LOOP,count=2,yes=listOf(prior,step))
        val branch=Step("条件",Kind.IF,text="HOME",otherwiseText="OTHER",yes=listOf(prior.copy()),no=listOf(loop))
        val source=Script(game,"嵌套",listOf(branch))
        val scene=byteArrayOf(1)
        val point=requireNotNull(InsertionPoint.child(source,step,0,1,false,scene))
        assertTrue(point.nested)
        assertEquals(1,point.address.index)
        val update=point.retarget(step.copy(text="INBOX"))
        assertEquals("INBOX",update.steps.single().no.single().yes.last().text)
        assertEquals(step.outcome,point.address.step(update).outcome)
        assertEquals("MAIL", point.plan(clip,false).steps.single().outcome?.text)
        assertTrue(runCatching { point.retarget(step.copy(outcome=null)) }.isFailure)
        assertNull(InsertionPoint.child(source,step,0,1,true,scene))
        assertNull(InsertionPoint.child(source,step,0,1,false,null))
        assertNull(InsertionPoint.child(source,step.copy(),0,1,false,scene))
        val shared=source.copy(steps=listOf(branch.copy(yes=listOf(step))))
        assertNull(InsertionPoint.child(shared,step,0,1,false,scene))
    }

    @Test fun optionalBlockSkipsOnlyBeforeTheFirstDispatch() {
        val pair = clip.copy(steps=listOf(tap.copy(outcome=Outcome("More")),tap.copy(text="More")))
        val items = point.plan(pair,true).steps
        assertEquals(TimeoutAction.SKIP_NEXT,items.first().onTimeout)
        assertEquals(1,items.first().skipCount)
        assertEquals(3000L,items.first().timeoutMs)
        assertEquals(TimeoutAction.PAUSE,items.last().onTimeout)
        assertEquals("MAIL",items.last().outcome?.text)
        assertTrue(items.none { it.allowRetry })
        assertEquals(TimeoutAction.SKIP_STEP,point.plan(clip,true).steps.single().onTimeout)
        assertEquals(TimeoutAction.PAUSE,point.plan(clip,false).steps.single().onTimeout)
        assertNull(tap.outcome)
        assertEquals(listOf(prior,step),original.steps)
    }

    @Test fun explicitEditsAllowScriptWordsButAutomaticBookmarksStillExcludeThem() {
        for (other in listOf(step.copy(text="领取"),step.copy(text="OK"),step.copy(name="购买"))) {
            assertNotNull(InsertionPoint.at(original.copy(steps=listOf(other)),other,0,1,false))
            assertFalse(other.safeDestination())
        }
        val edited=tap.copy(text="Confirm",outcome=Outcome("购买"))
        assertEquals(edited.outcome,point.plan(clip.copy(steps=listOf(edited)),false).steps.single().outcome)
    }

    @Test fun unsafeOrUnprovenCaptureNeverBuildsAnInsertion() {
        listOf(clip.copy(game=game.copy(pkg="example.other")),clip.copy(steps=emptyList()),
            clip.copy(steps=listOf(tap,tap)),clip.copy(steps=listOf(tap.copy(kind=Kind.TAP))),
            clip.copy(steps=listOf(tap.copy(text="Loading"))),
            clip.copy(steps=listOf(tap.copy(verifyResult=false))),
            clip.copy(steps=listOf(tap.copy(otherwiseText="Else"))),
            clip.copy(steps=listOf(tap.copy(outcome=Outcome("Loading"))))
        ).forEach { assertTrue(runCatching { point.plan(it,true) }.isFailure) }
    }

    @Test fun checkpointIsSingleUseBoundToDayRoundAndExactSavedScript() {
        val store = Store(folder.root)
        store.save(original)
        var today = "2026-01-02"
        val journal = ProgressJournal(store) { today }
        journal.save(original,2,4,1,true)
        val point = checkNotNull(ProgressJournal(Store(folder.root)) { today }.read(original))
        assertTrue(point.fromQueue)
        assertEquals(2,point.round)
        assertEquals(4,point.rounds)
        assertEquals("HOME",point.marker(original)?.text)
        assertNull(journal.read(original.copy(steps=listOf(prior,step.copy(text="Tasks")))))
        today = "2026-01-03"
        assertNull(journal.read(original))
        today = "2026-01-02"
        journal.consume(original,point)
        assertNull(journal.read(original))
        assertTrue(runCatching { journal.consume(original,point) }.isFailure)
        journal.save(original,2,4,1,true)
        assertTrue(runCatching { journal.consume(original,point) }.isFailure)
        store.save(original.copy(name="已编辑"))
        assertNull(journal.read(original))
    }

    @Test fun corruptAndAmbiguousBoundariesFailClosed() {
        val store = Store(folder.root)
        val journal = ProgressJournal(store) { "today" }
        File(folder.root,"last-verified.json").writeText("{")
        assertNull(journal.read(original))
        listOf(listOf(prior,step.copy(text="购买")),listOf(step.copy(outcome=null),step),
            listOf(prior.copy(breakAfter=true),step),listOf(prior,step.copy(kind=Kind.LOOP)),
            listOf(prior.copy(text="Loading"),step)).forEach { steps ->
            val script = original.copy(steps=steps)
            store.save(script)
            journal.save(script,1,1,1,false)
            assertNull(journal.read(script))
        }
        val script = original.copy(steps=listOf(step,prior))
        store.save(script)
        journal.save(script,1,1,1,false)
        assertEquals("Inbox",journal.read(script)?.marker(script)?.text)
        journal.invalidate()
        assertNull(journal.read(script))
    }

    @Test fun betweenRoundsRequiresAPreviousVerifiedMarkerAndAnObservableFirstStep() {
        val store=Store(folder.root)
        store.save(original)
        val journal=ProgressJournal(store) { "day" }
        journal.save(original,2,3,0,true)
        val point=requireNotNull(journal.read(original))
        assertEquals(2,point.round)
        assertEquals(0,point.next)
        assertEquals("Inbox",point.marker(original)?.text)
        journal.save(original,1,3,0,true)
        assertNull(journal.read(original))
        journal.save(original,2,3,0,false)
        assertNull(journal.read(original))
        val unknown=original.copy(steps=listOf(prior,step.copy(verifyResult=false)))
        store.save(unknown)
        journal.save(unknown,2,3,0,true)
        assertNull(journal.read(unknown))
    }
}
