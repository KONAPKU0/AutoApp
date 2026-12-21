package com.konpaku.autoapp.vision

import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.ui.widerAreas
import org.junit.Assert.*
import org.junit.Test

class MethodTrialTest {
    @Test fun timingCannotOutrankACorrectLocation() {
        val wrong = Trial(PictureMethod.ORB,listOf(.99f,0f),10)
        val fast = Trial(PictureMethod.TEMPLATE,listOf(.91f,.92f),100)
        val slow = Trial(PictureMethod.SCALE,listOf(.99f,.99f),500)
        assertEquals(listOf(fast,slow),listOf(slow,wrong,fast).ranked())
        assertFalse(Trial(PictureMethod.AKAZE,emptyList(),1).complete)
    }
    @Test fun expansionIsBoundedAndOnlyProposedInTheEditor() {
        val initial = Region(0,0,200,140)
        val all = widerAreas(initial,1280,720)
        assertEquals(Region(0,0,264,204),all.first())
        assertEquals(Region(0,0,1280,720),all.last())
        assertTrue(widerAreas(all.last(),1280,720).isEmpty())
    }
    @Test fun excludedImagesTravelWithCopies() {
        val group = ImageGroup(Region(10,20,120,100),listOf("day.png"),negative=listOf("no.png"))
        val step = Step("Test",Kind.WAIT_IMAGE,image="ok.png",imageGroup=group)
        val copied = step.mapAssets { "new-$it" }
        assertEquals(listOf("new-day.png","new-no.png"),copied.imageGroup?.assets)
    }
}
