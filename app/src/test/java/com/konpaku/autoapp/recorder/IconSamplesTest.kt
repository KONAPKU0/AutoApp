package com.konpaku.autoapp.recorder

import org.junit.Assert.*
import org.junit.Test

class IconSamplesTest {
    @Test fun samplingStatusDoesNotDrainOrReuseSamplesFromAnotherPage() {
        val samples = IconSamples()
        val a = frame(100)
        samples.offer(a)
        assertEquals(SampleStatus(0,false),samples.status(a))
        samples.offer(frame(380))
        val b = frame(660,moving=4)
        samples.offer(b)
        repeat(3) { assertEquals(SampleStatus(2,true),samples.status(b)) }
        assertEquals(listOf(380L,100L),samples.drain(b).map { it.time })
        assertEquals(0,samples.status(b).count)
        samples.offer(frame(940))
        val cut = frame(1220,0xffffff)
        samples.offer(cut)
        assertEquals(SampleStatus(0,false),samples.status(cut))
    }

    private fun frame(time: Long, color: Int = 0, bytes: Int = 16, moving: Int = 0): CapturedFrame =
        CapturedFrame(time, ByteArray(bytes), IntArray(40) { if (it < moving) color xor 0xffffff else color })

    @Test fun samplesBeforeTheTouchSpanSeveralSecondsWithoutDuplicatingTheSource() {
        val samples = IconSamples()
        repeat(30) { i -> samples.offer(frame(i * 140L, moving = i % 5)) }
        val chosen = samples.drain(frame(4_060L))
        assertEquals(4, chosen.size)
        assertEquals(chosen.map { it.time }.sortedDescending(), chosen.map { it.time })
        assertTrue(chosen.first().time - chosen.last().time >= 2_000L)
        assertTrue(chosen.all { 4_060L - it.time in 80L..3_000L })
        assertTrue(samples.drain(frame(4_400L)).isEmpty())
    }

    @Test fun sceneCutPauseAndFrameLossInvalidateOlderSamples() {
        val samples = IconSamples()
        samples.offer(frame(100))
        samples.offer(frame(500, 0xffffff))
        samples.offer(frame(800))
        assertEquals(listOf(800L), samples.drain(frame(1_100)).map { it.time })
        samples.offer(frame(1_300))
        samples.clearWindow()
        assertTrue(samples.drain(frame(1_800)).isEmpty())
        samples.offer(frame(2_000))
        samples.offer(frame(3_200))
        assertEquals(listOf(3_200L), samples.drain(frame(3_450)).map { it.time })
        samples.offer(frame(3_600))
        assertTrue(samples.drain(null).isEmpty())
        assertTrue(samples.drain(frame(3_890)).isEmpty())
    }

    @Test fun budgetsEvictOldFramesAndAnalysisConsumesSamplesOnlyOnce() {
        // One frame here takes 160 bytes of thumbnail and 16 bytes of image data.
        val samples = IconSamples(windowBytes = 360, historyBytes = 360)
        samples.offer(frame(100))
        samples.offer(frame(400))
        samples.offer(frame(700))
        val retained = samples.drain(frame(900))
        assertEquals(listOf(700L, 400L), retained.map { it.time })
        samples.keep(0, retained)
        samples.keep(1, listOf(frame(1200)))
        assertTrue(samples.take(0).isEmpty())
        assertEquals(1200L, samples.take(1).single().time)
        assertTrue(samples.take(1).isEmpty())
        samples.offer(frame(1500, bytes = 500))
        assertTrue(samples.drain(frame(1_800)).isEmpty())
        samples.keep(2, retained)
        samples.clear()
        assertTrue(samples.take(2).isEmpty())
    }
}
