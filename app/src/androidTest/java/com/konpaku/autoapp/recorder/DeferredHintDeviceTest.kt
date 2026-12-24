package com.konpaku.autoapp.recorder

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.ai.AssistOptions
import com.konpaku.autoapp.ai.LiveHint
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.vision.Vision
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/** Exercise real local vision with synthetic frames, without a game or device privileges. */
class DeferredHintDeviceTest {
    @Test fun sampleHintsCanBeDisabledAndClearAtEveryTouchBoundary() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as com.konpaku.autoapp.AutoApp
        val game = Game("test.samples","Sample",520,320)
        val samples = IconSamples()
        val frame = CapturedFrame(100,byteArrayOf(1),intArrayOf(0))
        samples.offer(frame)
        val next = CapturedFrame(400,byteArrayOf(2),intArrayOf(0))
        samples.offer(next)
        for (enabled in listOf(true,false)) {
            val advisor = LiveAdvisor(game,app.vision,AssistOptions(captureHints=enabled))
            try {
                advisor.observeSamples(samples,next)
                assertEquals(if (enabled) SampleStatus(1,false) else null,advisor.samples.value)
                advisor.clear()
                assertNull(advisor.samples.value)
                assertNull(advisor.prompt.value)
            } finally { advisor.stop() }
        }
        assertEquals(1,samples.drain(next).size)
    }

    @Test fun onlyExplicitDeferralSurvivesMoreGesturesAndFinalAnalysis() = scenario(collect = false)

    @Test fun optInCollectsOnlyUncertainUnansweredPromptsWithTheirReasons() = scenario(collect = true)

    private fun scenario(collect: Boolean) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "defer-${UUID.randomUUID()}")
        val store = Store(root)
        val game = Game("demo.sample", "演示", 520, 320)
        val vision = Vision(context)
        val advisor = LiveAdvisor(game, vision, AssistOptions(eachTap = true, mask = false,
            enhance = false, collectMissed = collect))
        try {
            val bitmap = Bitmap.createBitmap(game.width, game.height, Bitmap.Config.ARGB_8888)
            val bytes = ByteArrayOutputStream()
            try {
                Canvas(bitmap).apply {
                    drawColor(Color.rgb(15, 45, 60))
                    drawCircle(260f, 160f, 30f, Paint().apply { color = Color.WHITE })
                }
                bitmap.compress(Bitmap.CompressFormat.JPEG, 97, bytes)
            } finally { bitmap.recycle() }
            val frame = CapturedFrame(100L, bytes.toByteArray(), intArrayOf())
            val raw = Script(game, "录制", List(if (collect) 6 else 3) {
                Step("点击", x = 260, y = 160, before = "before-$it.jpg")
            })
            raw.steps.forEach { store.snapshot(raw, it.before, frame.jpeg) }
            store.saveRaw(raw)
            suspend fun prompt(i: Int) = withTimeout(30_000) {
                advisor.clear()
                advisor.tap(i, raw.steps[i], frame, null)
                advisor.prompt.filterNotNull().first()
            }
            val dismissed = prompt(0)
            assertFalse(advisor.autoCollects(LiveHint(0, "已读到文字")))
            assertEquals(collect, advisor.autoCollects(dismissed))
            assertTrue(advisor.expire(dismissed))
            if (collect) {
                val previous = prompt(1)
                val ignored = prompt(2)
                assertFalse(advisor.expire(previous))
                advisor.choose(ignored, null)
                assertFalse(advisor.expire(ignored))
                assertTrue(advisor.defer(prompt(3)))
                prompt(4)
                advisor.clear(ReviewSource.PAUSE)
                prompt(5)
                advisor.stop()
                store.save(advisor.selected(raw, store))
                val loaded = Store(root).scripts().single().steps
                assertEquals(listOf(ReviewSource.TIMEOUT, ReviewSource.NEXT_ACTION, null,
                    ReviewSource.MANUAL, ReviewSource.PAUSE, ReviewSource.RECORDING_END),
                    loaded.map { it.reviewHint?.source })
                assertTrue(loaded.all { it.kind == Kind.TAP && !it.manual })
                assertEquals(raw, store.raw(raw))
                return@runBlocking
            }
            val later = prompt(1)
            assertFalse(advisor.defer(dismissed))
            assertTrue(advisor.defer(later))
            assertFalse(advisor.defer(later))
            val now = prompt(2)
            advisor.choose(now, now.choices.first { it.template != null })
            advisor.stop()
            val working = advisor.selected(raw, store)
            assertEquals(raw.steps[0], working.steps[0])
            assertNull(working.steps[2].reviewHint)
            assertEquals(Kind.TAP_IMAGE, working.steps[2].kind)
            store.save(Analyzer(vision, store).analyze(working))
            val loaded = Store(root).scripts().single().steps[1]
            val saved = requireNotNull(loaded.reviewHint)
            assertEquals(later.detail, saved.detail)
            assertEquals(later.choices.map { it.caption }, saved.choices.map { it.caption })
            val choice = saved.choices.first { it.image.isNotEmpty() }
            assertArrayEquals(later.choices.first { it.template != null }.template, store.file(raw, choice.image).readBytes())
            assertNull(choice.applyTo(loaded).reviewHint)
            assertEquals(raw, store.raw(raw))
        } finally {
            advisor.stop()
            vision.close()
            root.deleteRecursively()
        }
    }
}
