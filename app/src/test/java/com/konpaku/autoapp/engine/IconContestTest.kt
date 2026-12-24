package com.konpaku.autoapp.engine

import org.junit.Assert.*
import org.junit.Test

class IconContestTest {
    private val original = listOf(1f, .82f)
    private val color = IconTrial(listOf(1f, .97f), .20f, listOf(.32f), true)

    @Test fun higherRawScoreCannotOverrideExplicitVetoOrCloseRival() {
        val exact = color.copy(scores = listOf(1f,1f))
        val bad = listOf(exact.copy(negatives = listOf(.88f)), exact.copy(lead = .05f))
        assertNull(bad.winner(original,.90f))
        assertEquals(2,(bad + color).winner(original,.90f))
    }

    @Test fun widerNegativeMarginCanBeatAOnePointAdvantage() {
        val close = color.copy(scores = listOf(1f,.98f), negatives = listOf(.83f))
        assertNull(close.rejected(original,.90f))
        assertEquals(1,listOf(close,color).winner(original,.90f))
        assertEquals(0,listOf(close,color).winner(original,.97f))
    }

    @Test fun rejectsInsufficientEvidenceAndKeepsHigherUserThreshold() {
        for (bad in listOf(
            color.copy(scores = listOf(1f)), color.copy(scores = listOf(1f, Float.NaN)),
            color.copy(lead = Float.NaN), color.copy(negatives = listOf(Float.NaN)),
            color.copy(scores = listOf(.98f,.99f)), color.copy(scores = listOf(1f,.91f)),
        )) assertNull(listOf(bad).winner(original,.90f))
        assertNull(listOf(color).winner(original,.98f))
    }

    @Test fun originalColorBreaksTiesButAnImprovedAlternativeCanStillWin() {
        val gray = color.copy(color = false, negatives = emptyList())
        val rgb = color.copy(negatives = emptyList())
        assertEquals(1,listOf(gray,rgb).winner(original,.90f))
        assertEquals(0,listOf(gray.copy(scores = listOf(1f,.99f)),rgb).winner(original,.90f))
    }

    @Test fun widespreadFadingOrDimmingCannotBeMaskedWhileSparseNoiseIsTolerated() {
        fun state(changes: Int, to: Int) = IconStateEvidence().apply {
            repeat(81) { observe(0xA08C6E, if (it < changes) to else 0xA08C6E) }
        }.preserved()
        assertFalse(state(81,0x878787))
        assertFalse(state(78,0x806C4E))
        assertTrue(state(6,0x878787))
        assertTrue(state(81,0x9F896C))
    }
}
