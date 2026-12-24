package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class ListLookupTest {
    private val area = Region(180,100,1050,650)
    private val rule = ListSearch(area)
    private val page = IntArray(100) { 125 }
    private val next = IntArray(100) { 60 }

    @Test fun onlyOneButtonWithinTheItemRowIsAccepted() {
        val search = rule.copy(action=ListAction.ROW,button="领取|受取",tolerance=16)
        val labels = listOf(ListWord("领取",1020,280),ListWord("受取",1010,225),
            ListWord("领取",1150,226), ListWord("已领取",870,225))
        assertEquals(Hit(1010,225),search.destination(200,238,labels))
        assertNull(search.destination(200,245,labels))
        assertTrue(runCatching { search.destination(200,225,labels + ListWord("领取",891,220)) }.isFailure)
    }

    @Test fun relativeTapFollowsItemAndRejectsOutsidePanel() {
        val search=rule.copy(action=ListAction.OFFSET,dx=400,dy=-15)
        assertEquals(Hit(700,290),search.destination(300,305,emptyList()))
        assertEquals(Hit(720,360),search.destination(320,375,emptyList()))
        assertNull(search.destination(700,300,emptyList()))
        assertNull(search.destination(140,300,emptyList()))
    }

    @Test fun swipeTraceIsBoundedAndFollowsTheChosenDirection() {
        for (direction in ListDirection.entries) {
            val trace=rule.copy(direction=direction).swipe().events
            assertTrue(trace.all { area.includes(it.x,it.y) })
            assertTrue(trace.zipWithNext().all { it.first.atMs < it.second.atMs })
            assertEquals(0,trace.first().action)
            assertEquals(1,trace.last().action)
            val deltaX=trace.last().x-trace.first().x
            val deltaY=trace.last().y-trace.first().y
            assertTrue(when(direction) {
                ListDirection.UP -> deltaY<0 && deltaX==0
                ListDirection.DOWN -> deltaY>0 && deltaX==0
                ListDirection.LEFT -> deltaX<0 && deltaY==0
                ListDirection.RIGHT -> deltaX>0 && deltaY==0
            })
        }
    }

    @Test fun motionLoadingAndInertiaInvalidatePriorObservations() {
        val cursor=ListCursor(rule)
        assertEquals(ListDecision.WAIT,cursor.observe(0,page,null))
        assertEquals(ListDecision.WAIT,cursor.observe(300,next,null))
        cursor.resetObservation()
        assertEquals(ListDecision.WAIT,cursor.observe(600,next,null))
        assertEquals(ListDecision.SWIPE,cursor.observe(850,next,null))
        cursor.afterSwipe(900,next)
        assertEquals(ListDecision.WAIT,cursor.observe(1250,next,null))
        assertEquals(ListDecision.WAIT,cursor.observe(1550,next,null))
        assertEquals(ListDecision.EDGE,cursor.observe(1900,next,null))
        assertEquals(ListDecision.WAIT,cursor.observe(2100,next,Hit(620,320)))
        assertEquals(ListDecision.MATCH,cursor.observe(2300,next,Hit(620,320)))
        assertEquals(1,cursor.count)
    }

    @Test fun limitSurvivesNewObservationsAndAnUnsteadyTargetIsNotPressed() {
        val cursor=ListCursor(rule.copy(limit=1))
        cursor.afterSwipe(0,page)
        cursor.resetObservation()
        assertEquals(ListDecision.WAIT,cursor.observe(800,next,null))
        assertEquals(ListDecision.LIMIT,cursor.observe(1000,next,null))
        assertEquals(ListDecision.WAIT,cursor.observe(1200,next,Hit(700,300)))
        assertEquals(ListDecision.WAIT,cursor.observe(1400,next,Hit(700,410)))
        assertEquals(ListDecision.MATCH,cursor.observe(1600,next,Hit(700,410)))
        assertTrue(runCatching { cursor.afterSwipe(1750,next) }.isFailure)
    }

    @Test fun validatesAreaAndCountsBeforeDispatchAndRoundTrips() {
        val game=Game("test.app","Test")
        val step=Step("查找",Kind.TAP_TEXT,text="素材",listSearch=rule)
        assertNull(rule.error(game,step))
        assertEquals(step,Json.decodeFromString<Step>(Json.encodeToString(step)))
        assertNotNull(rule.error(game,step.copy(kind=Kind.WAIT_TEXT)))
        assertNotNull(rule.copy(limit=31).error(game,step))
        assertNotNull(rule.copy(area=area.copy(top=-100)).error(game,step))
        assertNotNull(rule.copy(action=ListAction.ROW).error(game,step))
    }
}
