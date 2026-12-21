package com.konpaku.autoapp.ui

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Test

class TemplateAnalysisTest {
    private val box = Region(80, 40, 192, 104)
    private val game = Game("sample.ui", "Icons")
    private val mask = MaskGrid.empty.rectangle(.05f, .05f, .25f, .25f).encode()
    private val tap = Step("按钮", Kind.TAP_IMAGE, x = 177, y = 89, before = "before-1.jpg",
        image = "icon.png", delayMs = 500, templateBox = box, after = "after-1-300.jpg",
        outcome = Outcome(text = "Next"), onTimeout = TimeoutAction.SKIP_STEP)

    @Test fun automaticAnalysisRespectsSwitchesAndHandPaintedMasks() {
        val original = RecognitionRule.target(tap)
        assertTrue(original.shouldMask(true))
        assertFalse(original.shouldMask(false))
        assertFalse(original.copy(enhance = Enhancement(mask = mask)).shouldMask(true))
        val manual = Enhancement(mask = mask, weighted = true, autoMaskDisabled = true)
        val painted = original.copy(enhance = manual)
        assertFalse(painted.shouldMask(true))
        assertEquals(manual, painted.withImage(Replacement("new.png", box.padded(game), byteArrayOf()), box).enhance)
        assertFalse(original.copy(mode = MatchMode.TEXT).shouldMask(true))
    }

    @Test fun canOptOutEvenBeforeAMaskExistsAndKeepSavedMasksWithGlobalGenerationOff() {
        val raw = RecognitionRule.target(tap)
        assertTrue(raw.allowsMask(true))
        assertFalse(raw.allowsMask(false))
        assertFalse(raw.copy(enhance = Enhancement(autoMaskDisabled = true)).allowsMask(true))
        assertFalse(raw.copy(enhance = Enhancement(mask = mask)).allowsMask(true))
        assertTrue(raw.copy(enhance = Enhancement(mask = mask, weighted = true)).allowsMask(false))
    }

    @Test fun maskStaysOnItsTemplateAndDoesNotMoveTheTapOrModifyTextSettings() {
        val enhance = Enhancement(mask = mask, weighted = true, edges = true, contrast = 110)
        val rule = RecognitionRule.target(tap).copy(enhance = enhance)
        assertEquals(tap.copy(enhance = enhance), rule.applyTarget(tap))
        val switched = rule.withImage(Replacement("new.png", box.padded(game), byteArrayOf()), box)
        assertEquals(Enhancement(contrast = 110), switched.enhance)
        assertEquals(Enhancement(contrast = 110),
            rule.copy(mode = MatchMode.TEXT, text = "图标").applyTarget(tap).enhance)
    }

    @Test fun targetAndCompletionNeverShareEvidenceAcrossTheTapOrASplice() {
        val prior = tap.copy(before = "before-0.jpg", after = "after-0-600.jpg",
            frames = listOf("frame-0-200.jpg"))
        val script = Script(game, "Sample", listOf(prior, tap))
        assertEquals(listOf(tap.before, prior.after, prior.frames.single()), script.templateFrames(1, false))
        assertEquals(listOf(tap.after), script.templateFrames(1, true))
        for (other in listOf(prior.copy(breakAfter = true), prior.copy(enabled = false),
            prior.copy(before = "before-4.jpg"))) {
            assertEquals(listOf(tap.before), script.copy(steps = listOf(other, tap)).templateFrames(1, false))
        }
    }
}
