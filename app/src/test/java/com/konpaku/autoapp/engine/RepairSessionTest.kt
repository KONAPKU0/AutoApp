package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Test

class RepairSessionTest {
    private val original = Script(Game("sample.game","测试"),"核对",listOf(
        Step("首页",Kind.WAIT_TEXT,text="首页"),
        Step("完成",Kind.WAIT_TEXT,text="完成")
    ), recovery = Recovery(mode=FailureMode.STOP, maxMinutes=8))
    private val marker = ImageMarker("done.png", Region(20,30,140,110), .94f)

    @Test fun twoPausesAppendToLatestPersistedRevisionWithoutChangingExecutionObjects() {
        val session = RepairSession()
        val first = original.learnState(0,marker)
        session.saved(original,first)
        val second = session.baseline(original).learnState(1,marker.copy(image="also.png"))
        session.saved(first,second)
        assertEquals(listOf("done.png","also.png"),session.baseline(original).steps.flatMap { it.variants }.map { it.image })
        assertTrue(original.steps.all { it.variants.isEmpty() })
        assertTrue(runCatching { session.saved(original,first) }.isFailure)
        assertSame(original,RepairSession().baseline(original))
    }

    @Test fun partialPlayChangesOnlyTheSelectedMarkerOnDisk() {
        val running = original.startingAt(1)
        val session = RepairSession(original)
        assertFalse(running.steps.first().enabled)
        assertSame(original.steps.last(),running.steps.last())
        val edited = session.baseline(running).learnState(1,marker)
        session.saved(original,edited)
        assertTrue(session.baseline(running).steps.first().enabled)
        assertEquals(original.recovery,edited.recovery)
        assertEquals(listOf(marker),edited.steps.last().variants)
        val other = original.copy(id="other")
        assertSame(other,session.baseline(other))
    }
}
