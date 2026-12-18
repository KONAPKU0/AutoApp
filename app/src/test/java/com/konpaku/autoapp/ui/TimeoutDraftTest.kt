package com.konpaku.autoapp.ui

import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Outcome
import com.konpaku.autoapp.data.Step
import com.konpaku.autoapp.data.TimeoutAction
import org.junit.Assert.*
import org.junit.Test

class TimeoutDraftTest {
    private val original = Step("Menu", Kind.TAP_TEXT, text = "Menu", outcome = Outcome(text = "Home"))

    @Test fun optionalShortcutIsReversibleAndDoesNotChangeTheTarget() {
        val optional = TimeoutDraft(original).optional(true)
        assertTrue(optional.optional)
        val updated = optional.applyTo(original)
        assertEquals(original.copy(onTimeout = TimeoutAction.SKIP_STEP, timeoutMs = 3_000, manual = true), updated)
        assertEquals("可选 · 等待 3 秒", updated.timeoutSummary())
        assertSame(original, optional.optional(false).applyTo(original))
        assertEquals(15_000L, optional.select(TimeoutAction.PAUSE).applyTo(original).timeoutMs)
    }

    @Test fun manuallySetAndRecordedTimeoutsSurviveTheShortcut() {
        for (step in listOf(original.copy(manual = true), original.copy(timeoutMs = 120_000),
            original.copy(timeoutMs = 2_500))) {
            assertEquals(step.timeoutMs, TimeoutDraft(step).optional(true).applyTo(step).timeoutMs)
        }
        val changed = TimeoutDraft(original).optional(true).editTime("750")
        assertEquals(750L, changed.optional(false).applyTo(original).timeoutMs)
        assertEquals(750L, changed.optional(false).optional(true).applyTo(original).timeoutMs)
        assertEquals("可选 · 等待 750 ms", changed.applyTo(original).timeoutSummary())
    }

    @Test fun quickToggleRestoresThePreviousStrategyAndNumberOfSiblings() {
        val range = original.copy(onTimeout = TimeoutAction.SKIP_NEXT, skipCount = 5)
        val draft = TimeoutDraft(range).optional(true)
        assertSame(range, draft.optional(false).applyTo(range))
        val saved = draft.applyTo(range)
        assertEquals(TimeoutAction.INHERIT, TimeoutDraft(saved).optional(false).action)
        assertEquals(5, TimeoutDraft(saved).select(TimeoutAction.SKIP_NEXT).applyTo(saved).skipCount)
    }

    @Test fun invalidTimeOrActiveSkipCountCannotBeSaved() {
        val draft = TimeoutDraft(original)
        listOf("", "0", "-1", "3600001").forEach { assertFalse(draft.editTime(it).valid) }
        assertTrue(draft.editTime("3600000").valid)
        val range = draft.select(TimeoutAction.SKIP_NEXT)
        listOf("", "0", "-1", "1000").forEach {
            val invalid = range.copy(count = it)
            assertFalse(invalid.valid)
            assertThrows(IllegalArgumentException::class.java) { invalid.applyTo(original) }
            assertTrue(invalid.select(TimeoutAction.PAUSE).valid)
        }
        assertEquals(999, range.copy(count = "999").applyTo(original).skipCount)
    }

    @Test fun branchEditsPreserveChildrenAndAllStrategiesReopen() {
        val branch = Step("Check", Kind.IF, text = "Yes", otherwiseText = "No", yes = listOf(original))
        for (action in TimeoutAction.entries) {
            val edited = TimeoutDraft(branch).select(action).applyTo(branch)
            assertEquals(action, TimeoutDraft(edited).action)
            assertEquals(branch.yes, edited.yes)
            assertEquals(branch.no, edited.no)
        }
        assertTrue(Kind.IF.canTimeOut)
        assertTrue(Kind.LONG_PRESS.canTimeOut)
        assertFalse(Kind.STOP.canTimeOut)
        assertFalse(Kind.LOOP.canTimeOut)
    }
}
