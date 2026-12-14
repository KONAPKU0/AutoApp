package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Test

class PlaybackBudgetTest {
    @Test fun allRoundsShareOneDeadlineAndPauseTimeDoesNotCount() {
        val budget = PlaybackBudget(2,1_000)
        assertFalse(budget.expired(60_999))
        budget.excludePause(61_000,91_000)
        budget.excludePause(100_000,130_000)
        assertFalse(budget.expired(180_999))
        assertTrue(budget.expired(181_000))
        assertTrue(budget.expired(181_001))
    }

    @Test fun maxDurationDefaultsToOffAndRejectsNegativeValues() {
        val script = Script(Game("sample","示例"),"测试",listOf(Step("测试")))
        assertEquals(0,script.recovery.maxMinutes)
        checkScript(script,1,null)
        checkScript(script.copy(recovery = Recovery(maxMinutes = 10)),99,null)
        assertThrows(IllegalArgumentException::class.java) {
            checkScript(script.copy(recovery = Recovery(maxMinutes = -1)),1,null)
        }
        assertThrows(IllegalArgumentException::class.java) { PlaybackBudget(0,0L) }
        assertFalse(PlaybackBudget(Int.MAX_VALUE,0L).expired(Int.MAX_VALUE.toLong()))
    }
}
