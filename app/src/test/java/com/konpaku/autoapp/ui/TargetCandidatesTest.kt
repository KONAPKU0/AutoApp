package com.konpaku.autoapp.ui

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Test

class TargetCandidatesTest {
    private val area = Region(100, 100, 320, 215)
    private val box = Region(125, 120, 235, 160)
    private val step = Step("菜单", Kind.TAP_TEXT, x = 145, y = 145, manual = true,
        text = "误读", image = "old.png", timeoutMs = 4321, onTimeout = TimeoutAction.SKIP_STEP,
        delayMs = 789, outcome = Outcome("下一页"), after = "result.jpg")
    private val rule = RecognitionRule.target(step)
    private val enhancement = Enhancement(scale = 2, clahe = true)

    @Test fun containsAndFullTextAreVerifiedSeparatelyAndPreserveEditedStep() {
        val choices = rule.wordOptions("代行40", box, area, enhancement, true)
        assertEquals(listOf("代行", "代行40"), choices.map { it.text })
        assertEquals(listOf(true, false), choices.map { it.fuzzy })
        for (option in choices) {
            assertEquals(MatchMode.TEXT, option.mode)
            assertEquals("代行40", option.originalText)
            assertEquals(step.copy(text = option.text, image = "", region = area, templateBox = box,
                enhance = enhancement, fuzzy = option.fuzzy), option.applyTarget(step))
        }
    }

    @Test fun waitUsesOnlyExactTextAndCanBorrowThePreviousTapResult() {
        val wait = Step("等待", Kind.WAIT_TEXT, text = "误读")
        val script = Script(Game("example.review", "演示"), "检查", listOf(step, wait))
        assertEquals("result.jpg", targetSource(script, 1)?.path)
        assertNull(targetSource(script.copy(steps = listOf(step.copy(breakAfter = true), wait)), 1))
        assertNull(targetSource(script.copy(steps = listOf(step, step)), 1))
        val only = RecognitionRule.target(wait).wordOptions("代行40", box, area, enhancement, false).single()
        assertEquals("代行40", only.text)
        assertFalse(only.fuzzy)
        assertEquals(Kind.WAIT_TEXT, only.applyTarget(wait).kind)
    }

    @Test fun unsafeAndTransientLabelsAreNotProposed() {
        for (word in listOf("Loading", "確認", "购买", "1234", "ok|menu", "密码")) {
            assertTrue(word, rule.wordOptions(word, box, area, Enhancement(), true).isEmpty())
        }
    }
}
