package com.konpaku.autoapp.data

import com.konpaku.autoapp.ObservationPace
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StabilityTest {
    @get:Rule val folder = TemporaryFolder()
    private val step = Step("step",Kind.WAIT_TEXT,text="Widget")
    private val script = Script(Game("example.history","History"),"test",listOf(step))
    @Test fun separatesOptionalMissAndVerifiedWithoutChangingTheScript() {
        val store = Store(folder.newFolder())
        store.save(script)
        val stats = Stability(store,script,1)
        for (status in AttemptResult.entries) stats.record(step,status,20)
        val fresh = Stability(store,script,2)
        val track = fresh.track(step.copy(name="renamed"))
        assertEquals(1,track.absent)
        assertEquals(3, track.tested)
        assertEquals(33,track.percent)
        assertTrue(track.unstable)
        assertTrue(track.outdated(2))
        assertNull(fresh.track(step.copy(text="new")).percent)
        assertEquals(script,store.scripts().single())
        fresh.record(step,AttemptResult.VERIFIED,5000)
        assertFalse(fresh.track(step).outdated(2))
        fresh.clear()
        assertTrue(Stability(store,script,2).track(step).samples.isEmpty())
    }
    @Test fun predictsOnlyAfterThreeRecentVerifiedRunsAndBoundsHistory() {
        val store = Store(folder.newFolder())
        val stats = Stability(store,script,1)
        repeat(2) { stats.record(step,AttemptResult.VERIFIED,2400,4500) }
        assertEquals(0L,stats.track(step).typical(1,false))
        repeat(30) { stats.record(step,AttemptResult.VERIFIED,2400,4500) }
        val row = stats.track(step)
        assertEquals(20,row.samples.size)
        assertEquals(2400L,row.typical(1,false))
        assertEquals(4500L,row.typical(1,true))
        assertEquals(0L,row.typical(2,true))
        stats.record(step,AttemptResult.RESULT_MISS,0)
        assertEquals(0L,stats.track(step).typical(1,false))
    }
    @Test fun adaptiveDelayIsBoundedAndHonorsExplicitShortDeadlines() {
        assertEquals(600L,ObservationPace(4800).delayMs(true,false,8000))
        assertEquals(240L,ObservationPace(4800).delayMs(false,false,8000))
        assertEquals(240L,ObservationPace(4800).delayMs(true,false,3000))
        assertEquals(340L,ObservationPace(4800).delayMs(true,false,8000,true))
        assertEquals(120L,ObservationPace(4800).delayMs(true,false,120,true))
    }
    @Test fun inheritedMarkerAndChildAddressIdentifyAnObservation() {
        val store = Store(folder.newFolder())
        val click = Step("view",Kind.TAP_TEXT,text="view")
        fun branch(wait: Step) = script.copy(steps=listOf(Step("loop",Kind.LOOP,yes=listOf(click,wait))))
        val first = Stability(store,branch(step),1)
        first.record(click,AttemptResult.VERIFIED,400)
        assertEquals(1,Stability(store,branch(step),1).track(click).passed)
        assertEquals(0,Stability(store,branch(step.copy(text="Later")),1).track(click).passed)
    }
}
