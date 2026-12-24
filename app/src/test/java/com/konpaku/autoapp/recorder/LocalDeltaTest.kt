package com.konpaku.autoapp.recorder

import org.junit.Assert.*
import org.junit.Test

class LocalDeltaTest {
    private fun snapshot(button:Int = 0xf5a000, slider:Int = 0x111111) =
        IntArray(160*90) { i ->
            val x = i % 160
            val y = i / 160
            when {
                x in 120..135 && y in 36..51 -> button
                x in 40..99 && y in 40..47 -> slider
                else -> 0x111111
            }
        }

    @Test fun separatesGreyButtonFromBarAndReturnsFullResolutionCoordinates() {
        val after = snapshot(0x888888,0x00e0ff)
        val regions = stableDeltas(320,180,256,90,snapshot(),after,after.copyOf())
        assertEquals(2,regions.size)
        val button = regions.single { it.title == "按钮变灰" }
        assertTrue(button.box.left <= 240 && button.box.right >= 272)
        assertTrue(button.box.top <= 72 && button.box.bottom >= 104)
        assertTrue(button.percent > 30)
        val bar = regions.single { it.title == "横条变化" }
        assertTrue(bar.box.right < button.box.left)
    }

    @Test fun rejectsMotionOnEitherSideOfTouch() {
        val before = snapshot()
        val after = snapshot(0x888888,0x00e0ff)
        val other = snapshot(0x888888,0x990000)
        val movingBar = stableDeltas(320,180,256,90,before,after,other)
        assertEquals("按钮变灰",movingBar.single().title)
        assertTrue(stableDeltas(320,180,256,90,before,after,other,snapshot(0x111111)).isEmpty())
    }

    @Test fun rejectsLargeSceneCutsNoiseAndMissingObservations() {
        val before = snapshot()
        val after = snapshot(0x888888)
        val cut = IntArray(before.size) { 0xffffff }
        val noise = before.copyOf().also { it[12] = 0xffffff }
        assertTrue(stableDeltas(320,180,256,90,before,cut,cut).isEmpty())
        assertTrue(stableDeltas(320,180,256,90,before,after,null).isEmpty())
        assertTrue(stableDeltas(320,180,256,90,before,noise,noise).isEmpty())
        assertTrue(stableDeltas(320,180,256,90,before,after,before).isEmpty())
        assertTrue(stableDeltas(320,180,256,90,before,after,IntArray(10)).isEmpty())
    }

    @Test fun rejectsStaleFramesBeforeWaitingAndAfterCaptureLoss() {
        val frames = FrameTimeline(0L,intArrayOf(0))
        fun offer(t: Long) = frames.offer(CapturedFrame(t,byteArrayOf(),intArrayOf(0)))
        offer(300);offer(600)
        assertFalse(frames.capturedPair(700,900))
        offer(900)
        assertFalse(frames.capturedPair(700,1000))
        offer(1200)
        assertTrue(frames.capturedPair(700,1250))
        assertFalse(frames.capturedPair(700,2200))
        offer(2400)
        assertFalse(frames.capturedPair(700,2450))
    }
}
