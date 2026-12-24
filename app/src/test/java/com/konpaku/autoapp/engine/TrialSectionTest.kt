package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.Game
import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step
import org.junit.Assert.*
import org.junit.Test

class TrialSectionTest {
    private val target = Step("查找",Kind.TAP_TEXT,text="入口")
    private val body = Step("循环",Kind.LOOP,count=2,yes=listOf(target))
    private val script = Script(Game("test.local","示例"),"测试",
        listOf(target,target,body,target.copy(enabled=false),target))

    @Test fun selectionRequiresOneContiguousBlockAndEnabledEnds() {
        assertNull(TrialSection.selection(emptySet()))
        assertNull(TrialSection.selection(setOf(1,3)))
        assertNull(TrialSection.selection(setOf(-1,0)))
        assertEquals(TrialSection(1,2),TrialSection.selection(setOf(2,1)))
        assertEquals(TrialSection(2,2),TrialSection.selection(setOf(2)))
        TrialSection(2,4).validate(script)
        for (bad in listOf(TrialSection(3,4),TrialSection(0,3),TrialSection(4,0),TrialSection(2,5)))
            assertThrows(IllegalArgumentException::class.java) { bad.validate(script) }
    }

    @Test fun localIndicesDoNotEscapeBoundariesEvenAfterNestedSteps() {
        val section = TrialSection(1,2,true)
        val run = DebugRun(script,emptySet(),1,section)
        assertFalse(run.enter(1,target,body,false))
        run.leave()
        assertFalse(run.enter(2,body,null,false))
        assertFalse(run.enter(2,target,null,true))
        run.leave()
        assertThrows(IllegalStateException::class.java) { run.enter(4,target,null,false) }
        assertThrows(IllegalStateException::class.java) { run.enter(0,target,null,false) }
        assertThrows(IllegalArgumentException::class.java) { DebugRun(script,emptySet(),0,section) }
        assertTrue(DebugRun(script,emptySet(),0).enter(0,target,null,false))
    }

    @Test fun localReviewIncludesBranchChildrenAndKeepsOriginalPositions() {
        val section = TrialSection(1,2)
        val rows = script.simulationPositions().filter { section.allows(it.root) }
        assertEquals(listOf(1,2,2),rows.map { it.root })
        assertEquals(target,rows.last().step(script))
    }

    @Test fun candidatesMustBeEnabledAndMatchBothFrameLocationsAndBranches() {
        assertFalse(Step("坐标").possibleStart())
        assertFalse(body.possibleStart())
        assertFalse(target.copy(enabled=false).possibleStart())
        assertTrue(target.possibleStart())
        val a = StartHint(1,10,20,true,null,"入口")
        val b = StartHint(2,30,40,false,1,"状态")
        val first = listOf(a,b)
        assertEquals(listOf(a),stableStarts(first,listOf(a,b.copy(side=true))))
        assertEquals(listOf(b),stableStarts(first,listOf(a.copy(y=32),b)))
        assertTrue(stableStarts(first,listOf(b.copy(page=2),a.copy(index=4))).isEmpty())
    }
}
