package com.konpaku.autoapp.recorder

import org.junit.Assert.*
import org.junit.Test

class TouchMapTest {
    private fun frame(t:Long, outside:Int=0, inside:Int=0, far:Int=0, fade:Int=0):CapturedFrame {
        val map=IntArray(40*22) { i ->
            val x=i%40
            val y=i/40
            when {
                x in 18..22 && y in 9..13 -> if(inside==0) 0xffffff else inside
                x in 23..26 && y in 8..14 -> outside
                x<2 && y<4 -> far
                else -> 0x232323+fade
            }
        }
        return CapturedFrame(t,byteArrayOf(t.toByte()),IntArray(40),TouchMap(40,22,map))
    }

    @Test fun identicalNoiseAndDistantClockAreNotLocalEvidence() {
        val window=IconSamples()
        window.offer(frame(100))
        val source=frame(400)
        window.offer(source)
        assertEquals(0,window.status(source).count)
        window.offer(frame(600,0x020304))
        window.offer(frame(820,far=0xff0000))
        assertTrue(window.drain(frame(1_000),160,88).isEmpty())
    }

    @Test fun keepDifferentBackgroundsOnceAndDrainAtTouchBoundary() {
        val window=IconSamples()
        for ((i,c) in listOf(0xff0000,0x00ff00,0x00ff00,0x0000ff,0x0000ff).withIndex())
            window.offer(frame(100L+i*220,c))
        val result=window.drain(frame(1200),160,88)
        assertEquals(listOf(980L,540L,100L),result.map { it.time })
        assertTrue(window.drain(frame(1500),160,88).isEmpty())
    }

    @Test fun targetReplacementAndFadesCutOffEvenAnEarlierMatchingPage() {
        for (bad in listOf(frame(400,inside=0x111111),frame(400,fade=0x1c1c1c))) {
            val window=IconSamples()
            window.offer(frame(100,0xff0000))
            window.offer(bad)
            window.offer(frame(700,0x00ff00))
            assertEquals(listOf(700L),window.drain(frame(1000),160,88).map { it.time })
        }
    }

    @Test fun rejectionAtCropEdgesAndMemoryBoundHold() {
        val window=IconSamples(windowBytes=2000)
        window.offer(frame(100,0x00ff00))
        assertTrue(window.drain(frame(400),160,88).isEmpty())
        val map=requireNotNull(frame(0).map)
        assertEquals(-1,map.distance(map,-1,0))
        assertEquals(0,map.distance(map,0,0))
        assertEquals(0,map.distance(map,39,21))
    }
}
