package com.konpaku.autoapp.recorder

import com.konpaku.autoapp.data.Game
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step
import org.junit.Assert.*
import org.junit.Test

class FrameTimelineTest {
    @Test fun feedbackRequiresContinuousStillObservationsAndNeverDeclaresSuccess() {
        val timeline = FrameTimeline(0,frame(0,0).pixels)
        listOf(180L,450L,760L,1_000L).forEach { timeline.offer(frame(it,0)) }
        assertFalse(timeline.littleFeedback())
        timeline.offer(frame(1_400,0))
        assertTrue(timeline.littleFeedback())
        assertFalse(timeline.readyToFinish())
        timeline.offer(frame(1_600,0xffffff))
        assertFalse(timeline.littleFeedback())
        timeline.offer(frame(1_900,0))
        assertFalse(timeline.littleFeedback())
    }

    @Test fun noFeedbackWarningForSamplingGapOrUnknownBeforeImage() {
        for (source in listOf(null,frame(0,0).pixels)) {
            val timeline = FrameTimeline(0,source)
            listOf(180L,400L,600L,1_400L).forEach { timeline.offer(frame(it,0)) }
            assertFalse(timeline.littleFeedback())
        }
        val timeline = FrameTimeline(0,null)
        repeat(10) { timeline.offer(frame(150L*(it+1),0)) }
        assertFalse(timeline.littleFeedback())
    }

    private fun frame(time: Long, color: Int) =
        CapturedFrame(time, byteArrayOf(color.toByte()), IntArray(64) { color })

    @Test fun repeatedIntroAndFrozenLoadingNeverLockTheFinalCapture() {
        val history = FrameTimeline(0, frame(0, 0).pixels)
        for (i in 1..4) history.offer(frame(150L * i, 0))
        assertFalse(history.readyToFinish())
        for (i in 5..18) history.offer(frame(150L * i, 0xff0000))
        history.offer(frame(2800, 0x00ff00))
        assertFalse(history.readyToFinish())
        for (i in 20..24) history.offer(frame(150L * i, 0x00ff00))
        assertTrue(history.readyToFinish())
        assertEquals(3600L, history.latest?.time)
        val extras = history.earlier()
        assertTrue(extras.any { it.pixels.first() == 0xff0000 })
        assertEquals(0x00ff00, extras.last().pixels.first())
        assertTrue(extras.all { it.time < 3600 })
    }

    @Test fun ordinaryFinishCannotStopOnFirstFrozenTransition() {
        for (result in listOf(2_800L,8_000L,Long.MAX_VALUE)) {
            val timeline = FrameTimeline(0,frame(0,0).pixels)
            var stopped: Long? = null
            for (time in 150L..9_500L step 150L) {
                val rgb = when {
                    time < 750 -> 0
                    time < result -> 0xff0000
                    else -> 0x00ff00
                }
                timeline.offer(frame(time,rgb))
                if (timeline.readyToFinish()) { stopped = time; break }
            }
            if (result == Long.MAX_VALUE) assertNull(stopped)
            else assertTrue(stopped != null && stopped >= result + 450)
        }
    }

    @Test fun aLongAnimationKeepsOnlyThreeEarlierShotsAndTheLatest() {
        val history = FrameTimeline(0, null)
        repeat(500) { i -> history.offer(frame(150L * (i+1), i * 113)) }
        val times = history.earlier().map { it.time }
        assertTrue(times.size in 1..3)
        assertEquals(times.distinct().sorted(), times)
        assertTrue(times.all { it < 75_000 })
        assertEquals(75_000L, history.latest?.time)
    }

    @Test fun rejectsOldAndOutOfOrderCaptures() {
        val history = FrameTimeline(1_000, null)
        history.offer(frame(999, 0))
        history.offer(frame(1_000, 0))
        assertNull(history.latest)
        history.offer(frame(1_125, 1))
        history.offer(frame(1_050, 2))
        assertEquals(1_125L, history.latest?.time)
        assertTrue(history.earlier().isEmpty())
    }

    @Test fun identicalFramesCannotEndCaptureEarly() {
        val history = FrameTimeline(0, frame(0, 0xff).pixels)
        repeat(20) { i -> history.offer(frame((i+1) * 150L, 0xff)) }
        assertFalse(history.readyToFinish())
        assertEquals(1, history.earlier().size)
        assertTrue(history.earlier().single().time < history.latest!!.time)
    }

    @Test fun onlyAContiguousNextStepIsPreferred() {
        val first = Step("入口", before="before-5.jpg", after="after-5-3500.jpg",
            frames=listOf("frame-5-310.jpg", "frame-5-2960.jpg"))
        val next = Step("页面", before="before-6.jpg", delayMs=4000)
        val sample = Script(Game("test.frames", "样例"), "示例", listOf(first, next))
        val all = resultFrames(sample, 0)
        assertEquals(listOf(next.before, first.after, first.frames.last(), first.frames.first()), all.map { it.first })
        assertTrue(all[1].second.contains("3500 ms"))
        assertTrue(all[2].second.contains("2960 ms"))
        val paused = sample.copy(steps=listOf(first.copy(breakAfter=true),next))
        assertEquals(first.after, resultFrames(paused,0).first().first)
        val changed = sample.copy(steps=listOf(first,next.copy(before="before-7.jpg")))
        assertEquals(first.after, resultFrames(changed,0).first().first)
        val custom = first.copy(after="frame-12345678-1234-5678-1234-567812345678.png")
        val chosen = resultFrames(sample.copy(steps=listOf(custom,next)),0)
        assertEquals(custom.after, chosen.first().first)
        assertEquals(1, chosen.count { it.first == custom.after })
        assertTrue(resultFrames(sample, 12).isEmpty())
    }
}
