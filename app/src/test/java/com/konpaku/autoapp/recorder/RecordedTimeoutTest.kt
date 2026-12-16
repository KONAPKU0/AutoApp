package com.konpaku.autoapp.recorder

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Test

class RecordedTimeoutTest {
    private val clicked = Step("Open",before="before-1.jpg")
    private val next = Step("Manual",before="before-2.jpg",delayMs=24_000)
    private val script = Script(Game("test.local","Demo"),"Demo",listOf(clicked,next))
    @Test fun beforeCollapsingUserSelectedDelay() {
        val initial = script.withRecordedTimeouts()
        assertEquals(48_000L,initial.steps.first().timeoutMs)
        assertEquals(24_000L,initial.steps.last().delayMs)
        assertEquals(15_000L,script.steps.first().timeoutMs)
    }
    @Test fun breaksAndInvalidGapsAreNotInferred() {
        assertEquals(15_000L,script.copy(steps=listOf(clicked.copy(breakAfter=true),next))
            .withRecordedTimeouts().steps.first().timeoutMs)
        assertEquals(3_600_000L,script.copy(steps=listOf(clicked,next.copy(delayMs=Long.MAX_VALUE)))
            .withRecordedTimeouts().steps.first().timeoutMs)
    }
}
