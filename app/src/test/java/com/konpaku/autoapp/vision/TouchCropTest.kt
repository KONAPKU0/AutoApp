package com.konpaku.autoapp.vision

import org.junit.Assert.*
import org.junit.Test

class TouchCropTest {
    private val w=144
    private val h=96

    private fun scene(background:Int, left:Int=40, top:Int=32)=IntArray(w*h) { i ->
        if (i%w in left until left+32 && i/w in top until top+28) 0xf4ea16 else background
    }

    @Test fun offCentrePressUsesTheVisibleOutlineAndSurvivesBackgroundChanges() {
        val boxes=touchCrops(w,h,68,37,scene(0x102030),listOf(scene(0x881f59),scene(0x4060ae)))
        assertEquals(2,boxes.size)
        assertTrue(boxes.all {
            it.left<=40 && it.right>=72 && it.top<=32 && it.bottom>=60 &&
                68 in it.left until it.right && 37 in it.top until it.bottom &&
                (it.left+it.right)/2<64
        })
    }

    @Test fun clippedCandidatesStayOnScreenAndIncludeTouch() {
        val boxes=touchCrops(w,h,0,0,scene(0x102030,0,0),listOf(scene(0x4060ae,0,0)))
        // Use a small enough component that its closest outline reaches the corner gate.
        val edge=touchCrops(w,h,0,17,scene(0x102030,0,0),listOf(scene(0x4060ae,0,0)))
        assertTrue(edge.isNotEmpty())
        assertTrue((boxes+edge).all { it.left==0 && it.top>=0 && it.right<=w && it.bottom<=h })
        assertTrue(edge.all { 17 in it.top until it.bottom })
    }

    @Test fun aMovingOrDistantShapeCannotJustifyMovingTheTemplate() {
        assertTrue(touchCrops(w,h,70,45,scene(0),emptyList()).isEmpty())
        assertTrue(touchCrops(w,h,125,45,scene(0),listOf(scene(0x881f59))).isEmpty())
        assertTrue(touchCrops(w,h,52,44,scene(0),listOf(scene(0x881f59,left=90))).isEmpty())
        assertTrue(touchCrops(w,h,-1,45,scene(0),listOf(scene(0x881f59))).isEmpty())
    }

    @Test fun maskingMustNotHideAnUnstablePress() {
        val source=IntArray(81) { 0x123456 }
        assertTrue(stableTouch(source,IntArray(81) { 0x243653 }))
        assertFalse(stableTouch(source,IntArray(81) { if(it<22) 0xff0011 else source[it] }))
        assertFalse(stableTouch(source,IntArray(52)))
    }
}
