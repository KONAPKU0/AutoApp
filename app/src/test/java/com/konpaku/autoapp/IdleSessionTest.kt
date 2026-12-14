package com.konpaku.autoapp

import org.junit.Assert.*
import org.junit.Test

class IdleSessionTest {
    private val session = IdleSession().apply { foreground(true) }
    private fun show(playing:Boolean = true, game:Boolean = true, recording:Boolean = false, paused:Boolean = false) =
        session.enter(playing,game,recording,paused)
    private fun visible(playing:Boolean = true, game:Boolean = true, recording:Boolean = false, paused:Boolean = false) =
        session.visible(playing,game,recording,paused)

    @Test fun manualExitDoesNotReenterOnNewProgress() {
        assertFalse(visible())
        show()
        assertTrue(visible())
        session.dismiss()
        assertFalse(visible())
        assertFalse(visible(game = false))
        assertFalse(visible())
    }

    @Test fun batchKeepsItsScreenBetweenGamesAndRestoresWhenComplete() {
        show(game=false)
        assertTrue(visible(game=false))
        assertTrue(visible())
        assertTrue(visible(game=false))
        assertTrue(visible())
        assertFalse(visible(playing=false))
        assertFalse(visible(playing=false,game=false))
    }

    @Test fun previewDoesNotCoverARecordingAndNeedsAGame() {
        show(playing=false,game=false)
        assertFalse(visible(playing=false))
        show(playing=false,recording=true)
        assertFalse(visible(playing=false))
        show(playing=false)
        assertTrue(visible(playing=false))
        assertFalse(visible(playing=false,recording=true))
        assertFalse(visible(playing=false,game=false))
        assertFalse(visible())
    }

    @Test fun switchingAwayDismissesAndBackgroundRequestsAreIgnored() {
        show()
        session.foreground(false)
        assertFalse(visible())
        show()
        session.foreground(true)
        assertFalse(visible())
        show()
        assertTrue(visible())
    }

    @Test fun pausedOrInterruptedPlaybackCannotHideControls() {
        show(paused=true)
        assertFalse(visible())
        show()
        assertFalse(visible(paused=true))
        session.dismiss()
        assertFalse(visible())
    }
}
