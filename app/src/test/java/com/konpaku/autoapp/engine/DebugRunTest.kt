package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Test

class DebugRunTest {
    private val tap = Step("主菜单", Kind.TAP_TEXT, x=102, y=270, text="菜单")
    private val wait = Step("等待主页", Kind.WAIT_TEXT, text="主页")
    private val stop = Step("结束", Kind.STOP)
    private val script = Script(Game("example.debug","调试"), "试跑", listOf(tap,wait,stop))

    @Test fun breakpointsAreIndexedAndCopiedAtLaunch() {
        val stops = mutableSetOf(1)
        val run = DebugRun(script,stops,0)
        stops.clear()
        assertFalse(run.enter(0,tap,wait,false))
        run.leave()
        assertTrue(run.enter(1,wait,stop,false))
        assertEquals(1,run.point?.index)
        run.leave()
        assertNull(run.point)
        assertFalse(run.enter(2,stop,null,false))
    }

    @Test fun invalidDisabledOrUnreachableStartsAndBreakpointsAreRejected() {
        val disabled = script.copy(steps=listOf(tap.copy(enabled=false),wait))
        assertThrows(IllegalArgumentException::class.java) { DebugRun(disabled,emptySet(),0) }
        assertThrows(IllegalArgumentException::class.java) { DebugRun(script,setOf(0),1) }
        assertThrows(IllegalArgumentException::class.java) { DebugRun(script,setOf(3),0) }
        assertThrows(IllegalArgumentException::class.java) { DebugRun(script,emptySet(),-1) }
    }

    @Test fun singleStepEntersChildAndCannotSkipContainerOrNestedStep() {
        val run = DebugRun(script,emptySet(),0)
        val loop = Step("循环",Kind.LOOP,yes=listOf(tap))
        assertTrue(run.enter(0,loop,null,false))
        val parent = requireNotNull(run.point)
        assertFalse(parent.canSkip)
        run.stepOnce(parent)
        run.resume()
        assertTrue(run.enter(0,tap,null,true))
        val child = requireNotNull(run.point)
        assertFalse(child.canEdit)
        assertThrows(IllegalStateException::class.java) { run.skip(child) }
        assertThrows(IllegalStateException::class.java) { run.stepOnce(parent) }
        run.leave()
        assertFalse(run.enter(0,tap,null,true))
    }

    @Test fun stopAndBranchCannotBeSkipped() {
        val run = DebugRun(script,emptySet(),0)
        for (step in listOf(stop,Step("判断",Kind.IF,text="一",otherwiseText="二"))) {
            run.enter(0,step,null,false)
            val point = requireNotNull(run.point)
            assertFalse(point.canEdit)
            assertThrows(IllegalStateException::class.java) { run.skip(point) }
            run.leave()
        }
    }

    @Test fun skipIsConsumedOnceAndRearmsExactlyOneStop() {
        val run = DebugRun(script,emptySet(),0)
        assertTrue(run.enter(0,tap,wait,false))
        val point = requireNotNull(run.point)
        run.skip(point)
        assertThrows(IllegalStateException::class.java) { run.skip(point) }
        run.resume()
        assertEquals(DebugRun.Command.SKIP,run.consume())
        assertNull(run.consume())
        assertEquals(1,run.skipped)
        run.leave()
        assertTrue(run.enter(1,wait,stop,false))
        run.leave()
        assertFalse(run.enter(2,stop,null,false))
        assertEquals(0,DebugRun(script,emptySet(),0).skipped)
    }

    @Test fun staleAndSensitivePausesCannotModifyTarget() {
        val run = DebugRun(script,emptySet(),0)
        run.enter(0,tap,wait,false)
        val point = requireNotNull(run.point)
        run.resume()
        assertThrows(IllegalStateException::class.java) { run.validateEdit(point,tap) }
        assertNotSame(point,run.point)
        run.restrict()
        val restricted = requireNotNull(run.point)
        assertThrows(IllegalStateException::class.java) { run.validateEdit(restricted,tap) }
        assertThrows(IllegalStateException::class.java) { run.skip(restricted) }
    }

    @Test fun dispatchedTouchIsNeverEditableSkippableOrDispatchableAgain() {
        val run = DebugRun(script,emptySet(),0)
        run.enter(0,tap,wait,false)
        run.dispatch()
        run.resume()
        val sent = requireNotNull(run.point)
        assertTrue(sent.dispatched)
        assertThrows(IllegalStateException::class.java) { run.skip(sent) }
        assertThrows(IllegalStateException::class.java) { run.validateEdit(sent,tap) }
        assertThrows(IllegalStateException::class.java) { run.dispatch() }
    }

    @Test fun repairingATapOutsideTheOldReviewAreaDropsStaleChoices() {
        val choice = ReviewChoice("用菜单", Region(80, 230, 150, 330), text = "菜单")
        val pending = tap.copy(reviewHint = ReviewHint("原候选", listOf(choice)))
        val run = DebugRun(script.copy(steps = listOf(pending, wait, stop)), emptySet(), 0)
        run.enter(0, pending, wait, false)
        val point = requireNotNull(run.point)
        val repaired = run.validateEdit(point, pending.copy(x = 700, y = 450, text = "列表", reviewHint = null))
        run.replace(point, repaired)
        assertNull(repaired.steps[0].reviewHint)
        assertEquals(700, repaired.steps[0].x)
        assertEquals(listOf(wait, stop), repaired.steps.drop(1))
    }

    @Test fun liveEditChangesOnlyTheCurrentTargetAndKeepsSubsequentEdits() {
        val run = DebugRun(script,emptySet(),0)
        run.enter(0,tap,wait,false)
        val point = requireNotNull(run.point)
        val image = tap.copy(kind=Kind.TAP_IMAGE,image="target_42.png",text="",allowRetry=false)
        val candidate = run.validateEdit(point,image)
        assertThrows(IllegalArgumentException::class.java) {
            run.replace(point,candidate.copy(steps=candidate.steps.dropLast(1)))
        }
        run.replace(point,candidate)
        run.resume()
        assertEquals(DebugRun.Command.REPLACE,run.consume())
        assertEquals(image.copy(manual=true),run.point?.step)
        run.leave()
        run.enter(1,wait,stop,false)
        val another = run.validateEdit(requireNotNull(run.point),wait.copy(text="首页"))
        assertEquals(candidate.steps.first(),another.steps.first())
        assertEquals("首页",another.steps[1].text)
        assertEquals(tap,script.steps.first())
    }

    @Test fun repairCannotIntroduceNewActionsOrRelaxVerification() {
        val run = DebugRun(script,emptySet(),0)
        run.enter(0,tap,wait,false)
        val point = requireNotNull(run.point)
        assertEquals("菜单|购买",run.validateEdit(point,tap.copy(text="菜单|购买")).steps.first().text)
        listOf(wait,stop,tap.copy(text=""),tap.copy(kind=Kind.TAP),
            tap.copy(image="../other.png"),tap.copy(verifyResult=false),tap.copy(timeoutMs=500),
            tap.copy(yes=listOf(tap)),tap.copy(outcome=Outcome(text="完成")),
            tap.copy(events=listOf(Point(0,2,3,0,0),Point(1,2,3,0,50)))).forEach { invalid ->
            assertThrows(IllegalArgumentException::class.java) { run.validateEdit(point,invalid) }
        }
        run.leave()
        run.enter(1,wait,stop,false)
        assertThrows(IllegalArgumentException::class.java) {
            run.validateEdit(requireNotNull(run.point),tap)
        }
    }
}
