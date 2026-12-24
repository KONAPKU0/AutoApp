package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Test

class ResultConditionsTest {
    private val gone = Outcome(text="领取",sense=ResultSense.DISAPPEARS)
    private val reward = Outcome(text="已获得",more=listOf(gone))
    @Test fun requiresEvidenceAndRejectsAmbiguity() {
        assertFalse(gone.satisfied(false) { null })
        assertTrue(gone.satisfied(true) { false })
        assertFalse(gone.satisfied(true) { true })
        assertTrue(gone.satisfied(false) { false })
    }
    @Test fun mixedConditionsAndThresholds() {
        assertTrue(reward.satisfied(false) { false })
        assertFalse(reward.copy(all=true).satisfied(false) { false })
        assertTrue(reward.copy(all=true).satisfied(false) { it.text=="已获得" })
        assertFalse(changedPixels(100,5,.9f))
        assertTrue(changedPixels(100,14,.9f))
    }
    @Test fun secondaryPicturesFollowCopy() {
        val step=Step("点击",outcome=reward.copy(more=listOf(Outcome(image="a.png"))))
        assertEquals("ba.png",step.mapAssets { "b"+it }.outcome!!.more.single().image)
    }
}
