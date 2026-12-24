package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Test

class PausedTargetTest {
    private val tap=Step("入口",Kind.TAP_TEXT,text="任务",outcome=Outcome("进度"))
    private val script=Script(Game("sample","例"),"测试",listOf(tap))
    private val point=InsertionPoint.at(script,tap,0,2,false)!!

    @Test fun changesObservationWithoutChangingProgressOrAction() {
        val edit=point.retarget(tap.copy(text="任务列表",manual=true))
        assertEquals(script.id,edit.id)
        assertEquals(tap.outcome,edit.steps.single().outcome)
        assertEquals("任务列表",edit.steps.single().text)
        assertNull(InsertionPoint.at(script,tap,0,2,true))
    }
    @Test fun rejectsChangedResultsAndUnstableTargets() {
        for (text in listOf("购买","确认")) assertEquals(text,point.retarget(tap.copy(text=text)).steps.single().text)
        for (edit in listOf(tap.copy(text="Loading"),tap.copy(outcome=null),tap.copy(kind=Kind.SWIPE),
            tap.copy(timeoutMs=1))) assertTrue(runCatching { point.retarget(edit) }.isFailure)
    }
}
