package com.konpaku.autoapp.device

import org.junit.Assert.*
import org.junit.Test

class DisplayHandoffTest {
    @Test fun asyncReleasePrecedesNextAllocation() {
        val lock=DisplayHandoff()
        var time=0L
        assertTrue(lock.awaitRelease({ error("no previous display") }, { error("no delay") }))
        repeat(500) { i ->
            val until=time+150L
            lock.releasing(i+1)
            lock.releasing(-1)
            assertTrue(lock.awaitRelease({ assertEquals(i+1,it); time<until },{time+=it}))
            assertEquals(until,time)
        }
    }
    @Test fun slowOrFailedReleaseCannotOverlapGames() {
        val lock=DisplayHandoff()
        var time=0L
        lock.releasing(7)
        assertFalse(lock.awaitRelease({true},{time+=it}))
        assertEquals(2000L,time)
        assertTrue(runCatching { lock.awaitRelease({error("device disconnected")},{}) }.isFailure)
        assertTrue(lock.awaitRelease({assertEquals(7,it);false},{error("already gone")}))
    }
}
