package com.konpaku.autoapp.ui

import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.VerifiedProgress
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class QuickWorkTest {
    private val game=Game("test.quick","示例")
    private val one=Script(game,"日常",listOf(Step("检查",Kind.WAIT_TEXT,text="Menu")))
    private val two=one.copy(id="two")
    private val failure=TaskRecord("run","2028-01-01",game.pkg,game.name,"flow","流程","part",one.id,
        one.name,1,TaskState.REVIEW,1,120)

    @Test fun onlyIndependentScriptsWithinTheGameProfileAreOffered() {
        val items=listOf(one,two,one.copy(id="group",shared=true),one.copy(id="other",game=game.copy(dpi=240)),
            one.copy(id="disabled",steps=listOf(one.steps.first().copy(enabled=false))),
            one.copy(id="gone",game=game.copy(pkg="test.other")),one.copy(id="return"))
        val before=LedgerSnapshot(selected=setOf("flow"))
        val plan=FlowPlan(game,"流程",id="flow",launchId=two.id)
        val menu=quickWork(listOf(game),items,listOf(plan),before,emptyList(),null) { GameAssist(returnId="return") }
        assertEquals(listOf(one),menu.scripts)
        assertEquals(one,menu.choose(null))
        assertTrue(menu.singleRun(one))
        assertFalse(menu.singleRun(two))
        assertEquals(before,menu.ledger)
    }

    @Test fun staleOrDeletedPinDoesNotSubstituteAnotherScriptByName() {
        val menu=quickWork(listOf(game),listOf(one,two),emptyList(),LedgerSnapshot(),emptyList(),null) { GameAssist() }
        assertNull(menu.choose(null))
        assertEquals(two,menu.choose(two.quickKey()))
        assertNull(menu.copy(scripts=listOf(one)).choose(two.quickKey()))
        assertNull(menu.choose(two.copy(game=game.copy(pkg="another")).quickKey()))
        assertFalse(menu.singleRun(one.copy(name="已编辑")))
    }

    @Test fun deferredStepsInDifferentBranchesAppearOnceAndBlockShortcutUntilReviewed() {
        val marked=one.steps.single().copy(reviewHint=ReviewHint("请确认按钮"))
        val edited=one.copy(steps=listOf(Step("条件",Kind.IF,yes=listOf(marked),no=listOf(marked))))
        val menu=quickWork(listOf(game),listOf(edited,two),emptyList(),LedgerSnapshot(),emptyList(),null) { GameAssist() }
        assertEquals(2,menu.todos.single().count)
        assertTrue("请确认按钮" in menu.todos.single().first)
        assertFalse(menu.singleRun(edited))
        assertTrue(menu.singleRun(two))
        assertTrue(recordingTodos(listOf(one,two)).isEmpty())
    }

    @Test fun lastIncidentAndPendingBoundaryNeverResumeAutomatically() {
        val history=listOf(failure,failure.copy(state=TaskState.VERIFIED,runId="success",updatedAt=200))
        val ledger=LedgerSnapshot(records=listOf(failure),history=history,settings=mapOf(game.pkg to GameDay("UTC")))
        val menu=quickWork(listOf(game),listOf(one,two),emptyList(),ledger,emptyList(),null) { GameAssist() }
        assertEquals(failure,menu.incident)
        assertFalse(menu.singleRun(one,Instant.parse("2028-01-01T12:00:00Z")))
        assertTrue(menu.singleRun(one,Instant.parse("2028-01-02T12:00:00Z")))
        val withPoint=menu.copy(checkpoint=one to VerifiedProgress(one.id,failure.date,1,"",1,1,1,false))
        assertFalse(withPoint.singleRun(two))
        assertSame(ledger,withPoint.ledger)
        val single=failure.copy(updatedAt=250,startedAt=250,scriptId=two.id,planId="",runId="individual")
        val newer=quickWork(listOf(game),listOf(one,two),emptyList(),ledger,listOf(single),null) { GameAssist() }
        assertEquals(single,newer.incident)
    }

    @Test fun unresolvedWeeklySlotAndChangedRepeatCountStillRequireReview() {
        val monday=failure.copy(date="2028-01-03")
        val plan=FlowPlan(game,"示例流程",id=monday.planId,parts=listOf(
            FlowPart(one.id,id=monday.partId,weeklyReset=1,repeatCount=2)))
        val tuesday=Instant.parse("2028-01-04T12:00:00Z")
        for (state in listOf(TaskState.REVIEW,TaskState.VERIFIED)) {
            val ledger=LedgerSnapshot(records=listOf(monday.copy(state=state)),settings=mapOf(game.pkg to GameDay("UTC")))
            val menu=quickWork(listOf(game),listOf(one),listOf(plan),ledger,emptyList(),null) { GameAssist() }
            assertFalse(menu.singleRun(one,tuesday))
            assertTrue(menu.singleRun(one,tuesday.plusSeconds(7*86400L)))
        }
    }
}
