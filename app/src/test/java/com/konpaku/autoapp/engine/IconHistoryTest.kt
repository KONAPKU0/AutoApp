package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.ui.RecognitionRule
import org.junit.Assert.*
import org.junit.Test

class IconHistoryTest {
    private val prior = listOf(1f,.85f,.86f)
    private val good = listOf(1f,.96f,.95f)
    private val seen = listOf(.5f,.84f)

    @Test fun holdoutAndNegativesCanVetoAndThresholdNeverDrops() {
        assertTrue(improvesHistory(prior,good,seen,.90f))
        assertFalse(improvesHistory(prior,good,seen,.96f))
        assertFalse(improvesHistory(prior,good,seen + .87f,.90f))
        assertFalse(improvesHistory(prior,good,seen + Float.NaN,.90f))
        assertFalse(improvesHistory(prior,good.dropLast(1),seen,.90f))
        assertFalse(improvesHistory(prior,good.dropLast(1) + .89f,seen,.90f))
        assertFalse(improvesHistory(good,good,seen,.90f))
        assertFalse(improvesHistory(listOf(1f,.99f,.81f),good,seen,.90f))
    }

    @Test fun negativeOnlyCanCollectButNeverAutoRepair() {
        val box = Region(100,100,160,160)
        val target = Step("打开图标",Kind.TAP_IMAGE,x=130,y=130,templateBox=box,
            region=Region(80,80,200,200),before="source.png",image="icon.png",
            outcome=Outcome(text="图鉴"),imageGroup=ImageGroup(box,negative=listOf("other.png")))
        assertTrue(target.canCollectIcon())
        assertFalse(target.canCalibrateIcon())
        assertFalse(target.copy(verifyResult=false).canCollectIcon())
        assertFalse(target.copy(enhance=Enhancement(autoMaskDisabled=true)).canCollectIcon())
        assertFalse(target.copy(imageGroup=ImageGroup(box,extra=listOf("extra.png"))).canCollectIcon())
    }

    @Test fun fallbackKeepsDistinctAnchorsAndRejectsSplitWords() {
        val step = Step("打开图鉴",Kind.TAP_TEXT,x=125,y=110,text="图鉴",image="icon.png",
            templateBox=Region(85,80,205,140),textAnchor=Region(100,100,200,120))
        val edited = RecognitionRule.target(step).applyTarget(step)
        assertEquals(step.templateBox,edited.templateBox)
        assertEquals(step.textAnchor,edited.textAnchor)
        assertEquals(Hit(250,72),edited.recordedTextHit(Region(220,60,340,84)))
        assertNull(edited.recordedTextHit(Region(220,60,255,84)))
        assertNull(edited.copy(x=80).recordedTextHit(Region(220,60,340,84)))
        assertNull(edited.copy(textAnchor=null).recordedTextHit(Region(220,60,340,84)))
    }
}
