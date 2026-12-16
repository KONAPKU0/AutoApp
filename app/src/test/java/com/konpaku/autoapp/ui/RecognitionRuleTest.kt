package com.konpaku.autoapp.ui

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Test

class RecognitionRuleTest {
    private val game = Game("sample.ui", "Demo")
    private val area = Region(100, 260, 156, 300)
    private val button = Step("测试", Kind.TAP_TEXT, x = 184, y = 277, text = "代行40", image = "button.png")

    @Test fun switchingToTextOnlyRemovesImageFallbackAndKeepsChosenCharacters() {
        val target = RecognitionRule.target(button).copy(mode = MatchMode.TEXT)
            .withText("代行40", area, game).copy(text = "代行")
        val changed = target.applyTarget(button)
        assertEquals("代行", changed.text)
        assertEquals("", changed.image)
        assertTrue(changed.fuzzy)
        assertEquals(area, changed.templateBox)
        assertEquals(area.padded(game), changed.region)
        assertEquals("代行40", target.originalText)
    }

    @Test fun imageAnchorNeedNotContainTheFinger() {
        val crop = Replacement("fresh.png", area.padded(game), byteArrayOf())
        val rule = RecognitionRule.target(button).copy(mode = MatchMode.IMAGE).withImage(crop, area)
        val changed = rule.applyTarget(button)
        assertEquals(Kind.TAP_IMAGE, changed.kind)
        assertEquals("", changed.text)
        assertEquals("fresh.png", changed.image)
        assertEquals(area, changed.templateBox)
        assertEquals(184, changed.x)
        assertEquals(277, changed.y)
    }

    @Test fun noAccidentalLossOfImageLabelOrRegionWhenChangingSettings() {
        val existing = button.copy(kind = Kind.TAP_IMAGE, templateBox = area, region = area.padded(game))
        assertEquals(existing, RecognitionRule.target(existing).applyTarget(existing))
        val result = Outcome("ミッション", "title.png", area)
        val edited = RecognitionRule.result(result).copy(text = "デイリー").applyResult(result)
        assertEquals(result.copy(text = "デイリー"), edited)
    }

    @Test fun invalidResultsDoNotBecomeMarkers() {
        val empty = RecognitionRule.result(null)
        assertNull(empty.applyResult(null))
        assertNull(empty.error(true))
        assertNotNull(empty.copy(text = "Loading").error(true))
        assertNotNull(empty.copy(text = "任務|").error(true))
        assertNotNull(empty.copy(mode = MatchMode.IMAGE).error(true))
        assertNull(empty.copy(text = "アクティビティ").error(true))
    }

    @Test fun waitsKeepTheirReadOnlySemantics() {
        val step = Step("Wait", Kind.WAIT_IMAGE, image = "old.png")
        val rule = RecognitionRule.target(step).withText("ホーム", area, game)
        val changed = rule.applyTarget(step)
        assertEquals(Kind.WAIT_TEXT, changed.kind)
        assertNull(changed.templateBox)
        assertEquals("ホーム", changed.text)
    }
}
