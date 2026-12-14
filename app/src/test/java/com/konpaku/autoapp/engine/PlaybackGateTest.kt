package com.konpaku.autoapp.engine

import com.konpaku.autoapp.engine.PlaybackGate.State
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackGateTest {
    @Test fun manualPauseWaitsForContactRelease() = runBlocking {
        val gate = PlaybackGate()
        gate.begin()
        gate.pause()
        val released = async(start = CoroutineStart.UNDISPATCHED) { gate.awaitPaused() }
        gate.resume()
        assertFalse(released.isCompleted)
        assertEquals(State.PAUSING, gate.state)
        assertTrue(gate.acknowledged(State.PAUSING))
        withTimeout(1_000) { released.await() }
        gate.resume()
        assertEquals(State.RUNNING, gate.state)
    }

    @Test fun stopAndFailureWakeOutstandingPauseWaitersAfterCleanup() = runBlocking {
        for (stop in listOf(false, true)) {
            val gate = PlaybackGate()
            gate.begin()
            gate.pause()
            if (stop) gate.stop()
            val wait = async(start = CoroutineStart.UNDISPATCHED) { gate.awaitPaused() }
            assertFalse(wait.isCompleted)
            gate.end()
            withTimeout(1_000) { wait.await() }
            assertEquals(if (stop) State.STOPPED else State.PAUSED, gate.state)
        }
    }

    @Test fun pauseBeforeStartAndAutomaticPauseNeedNoExtraAcknowledgement() = runBlocking {
        val gate = PlaybackGate()
        gate.pause()
        withTimeout(1_000) { gate.awaitPaused() }
        gate.resume()
        gate.begin()
        assertTrue(gate.acknowledged(State.RUNNING))
        withTimeout(1_000) { gate.awaitPaused() }
    }
}
