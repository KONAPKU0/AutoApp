package com.konpaku.autoapp.recorder

import com.konpaku.autoapp.data.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GesturesTest {
    @Test fun timingAndGap() {
        val input = Gestures()
        assertNull(input.feed(0, 5, 6, 0, 350))
        val tap = input.feed(1, 7, 5, 0, 390)!!
        assertEquals(Kind.TAP, tap.kind)
        assertEquals(40L, tap.durationMs)
        assertEquals(0L, tap.delayMs)
        input.feed(0, 10, 10, 1, 550)
        val long = input.feed(1, 10, 10, 1, 1060)!!
        assertEquals(Kind.LONG_PRESS, long.kind)
        assertEquals(160L, long.delayMs)
        assertEquals(510L, long.events.last().atMs)
    }

    @Test fun dragWhichReturnsToOriginIsStillASwipe() {
        val input = Gestures()
        input.feed(0, 5, 6, 5, 0)
        input.feed(2, 5, 150, 5, 100)
        val drag = input.feed(1, 5, 6, 5, 200)!!
        assertEquals(Kind.SWIPE, drag.kind)
        assertEquals(listOf(0L, 100L, 200L), drag.events.map { it.atMs })
    }

    @Test fun multiPointerGestureWaitsForLastUp() {
        val input = Gestures()
        input.feed(0, 20, 25, 1, 0)
        input.feed(0, 50, 70, 3, 12)
        input.feed(2, 22, 25, 1, 20)
        assertNull(input.feed(1, 15, 6, 1, 80))
        val gesture = input.feed(1, 75, 80, 3, 150)!!
        assertEquals(Kind.TRACE, gesture.kind)
        assertEquals(listOf(1, 3, 1, 1, 3), gesture.events.map { it.contact })
    }

    @Test fun cancelDropsPartialGestureAndPauseGap() {
        val input = Gestures()
        input.feed(0, 12, 0, 1, 0)
        input.feed(1, 12, 0, 1, 35)
        input.feed(0, 0, 0, 0, 125)
        input.feed(3, 0, 0, 0, 140)
        assertNull(input.feed(1, 0, 0, 0, 240))
        input.feed(0, 20, 60, 0, 80000)
        assertEquals(0L, input.feed(1, 20, 60, 0, 80070)!!.delayMs)
    }
}
