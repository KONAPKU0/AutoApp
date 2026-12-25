package com.konpaku.autoapp.recorder

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.data.Game
import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step
import com.konpaku.autoapp.data.Store
import com.konpaku.autoapp.vision.Vision
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OutcomeExtractorDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.cacheDir, "outcome-" + UUID.randomUUID())
    private val store = Store(folder)
    private val vision = Vision(context)
    private val analyzer = Analyzer(vision, store)
    private val game = Game("test.local", "模拟游戏", 512, 320)
    private val first = Step("点击", x = 80, y = 245, before = "before-0.jpg", after = "after-0.jpg")
    private val next = Step("点击", x = 386, y = 180, before = "before-1.jpg", delayMs = 65_000)
    private val raw = Script(game, "加载测试", listOf(first, next))

    private fun frame(title: String = "", icon: Boolean = false, loading: Boolean = false): ByteArray {
        val bitmap = Bitmap.createBitmap(game.width, game.height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.rgb(24, 34, 46))
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 48f
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText(title, 256f, 66f, paint)
            if (loading) canvas.drawText("Loading", 256f, 177f, paint)
            canvas.drawCircle(80f, 245f, 24f, paint)
            if (icon) canvas.drawCircle(386f, 180f, 22f, paint)
            val output = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 97, output)
            return output.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    @After fun cleanup() {
        vision.close()
        folder.deleteRecursively()
    }

    @Test fun headerAlreadyPresentOnALoadingPageCannotBecomeTheSuccessCondition() = runBlocking {
        val input = raw.copy(steps=listOf(first.copy(frames=listOf("frame-0-750.jpg","frame-0-8200.jpg"))))
        store.snapshot(input, first.before, frame())
        store.snapshot(input, "frame-0-750.jpg", frame("REWARDS",loading=true))
        store.snapshot(input, "frame-0-8200.jpg", frame("REWARDS"))
        store.snapshot(input, first.after, frame("REWARDS"))
        val review=OutcomeExtractor(input,store,vision).review(0)
        assertTrue(review.candidates.any { it.seenEarly && !it.automatic })
        assertNull(analyzer.analyze(input).steps.single().outcome)
    }

    @Test fun ignoresEarlyLoadingAndUsesFollowingFrameWithoutEditingSource() = runBlocking {
        store.snapshot(raw, first.before, frame())
        store.snapshot(raw, first.after, frame("Loading"))
        store.snapshot(raw, next.before, frame("REWARDS"))
        val sample = raw.copy(steps = listOf(first.copy(frames=listOf("frame-0-800.jpg")),next))
        store.snapshot(sample,"frame-0-800.jpg",frame("REWARDS"))
        store.saveRaw(sample)
        val generated = analyzer.analyze(sample)
        val result = requireNotNull(generated.steps.first().outcome)
        assertEquals("REWARDS", result.text.uppercase())
        assertEquals(130_000L, generated.steps.first().timeoutMs)
        assertTrue(store.file(raw, result.image).isFile)
        assertEquals(sample, store.raw(sample))

        val edited = sample.steps.first().copy(name = "自定义", kind = Kind.TAP_IMAGE, image = "original.png", timeoutMs = 90_000)
        val old = raw.copy(steps = listOf(edited, next))
        val inferred = analyzer.inferOutcomes(old)
        assertEquals(edited.copy(outcome = result), inferred.steps.first())
        assertEquals(inferred, analyzer.inferOutcomes(inferred))
    }

    @Test fun finalTapNeedsDistinctDestinationAndBreakPreventsBorrowingNextFrame() = runBlocking {
        store.snapshot(raw, first.before, frame())
        store.snapshot(raw, first.after, frame())
        store.snapshot(raw, next.before, frame("REWARDS"))
        val paused = raw.copy(steps = listOf(first.copy(breakAfter = true), next))
        assertNull(analyzer.inferOutcomes(paused).steps.first().outcome)
        val single = raw.copy(steps = listOf(first))
        store.snapshot(raw, first.after, frame("REWARDS"))
        assertNull(analyzer.inferOutcomes(single).steps.first().outcome)
        val review = OutcomeExtractor(single,store,vision).review(0)
        assertTrue(review.candidates.any { !it.automatic && it.text.uppercase()=="REWARDS" })
        val stable = raw.copy(steps=listOf(first.copy(frames=listOf("frame-0-780.jpg"))))
        store.snapshot(raw,"frame-0-780.jpg",frame("REWARDS"))
        assertNotNull(analyzer.inferOutcomes(stable).steps.first().outcome)
        store.snapshot(raw, first.before, frame("REWARDS"))
        assertNull(analyzer.inferOutcomes(stable).steps.first().outcome)
    }

    @Test fun iconOnlyResultRequiresTwoMatchingFrames() = runBlocking {
        store.snapshot(raw, first.before, frame())
        store.snapshot(raw, first.after, frame())
        store.snapshot(raw, next.before, frame(icon = true))
        assertNull(analyzer.inferOutcomes(raw).steps.first().outcome)
        store.snapshot(raw, first.after, frame(icon = true))
        val result = requireNotNull(analyzer.inferOutcomes(raw).steps.first().outcome)
        assertTrue(result.text.isBlank() && result.image.isNotBlank())
    }

    @Test fun historyIsSelectableAndLoadingCannotBeSilentlyAccepted() = runBlocking {
        val frames = listOf("frame-0-300.jpg", "frame-0-600.jpg", "frame-0-1800.jpg")
        val current = first.copy(frames=frames, after="after-0-2400.jpg")
        val sample = raw.copy(steps=listOf(current))
        store.snapshot(sample, current.before, frame())
        store.snapshot(sample, frames[0], frame())
        store.snapshot(sample, frames[1], frame("Loading"))
        store.snapshot(sample, frames[2], frame("REWARDS"))
        store.snapshot(sample, current.after, frame("REWARDS"))
        val reader = OutcomeExtractor(sample, store, vision)
        val loading = reader.review(0, frames[1])
        assertEquals(frames[1], loading.file)
        assertTrue(loading.candidates.isEmpty())
        val review = reader.review(0)
        assertEquals(current.after, review.file)
        assertTrue(review.candidates.any { it.automatic && it.text.uppercase()=="REWARDS" })
        assertTrue(store.file(sample,current.after).parentFile!!.listFiles().orEmpty().none { it.name.startsWith("outcome-") })
        assertNotNull(analyzer.inferOutcomes(sample).steps.first().outcome)
        store.snapshot(sample, current.after, frame("Loading"))
        assertNull(analyzer.inferOutcomes(sample).steps.first().outcome)
    }

    @Test fun persistentPageTitleDuringLoadingIsNotAnIndependentWitness() = runBlocking {
        val current = first.copy(frames=listOf("frame-0-550.jpg"))
        val sample = raw.copy(steps=listOf(current))
        store.snapshot(sample,current.before,frame())
        store.snapshot(sample,current.after,frame("REWARDS"))
        store.snapshot(sample,current.frames.single(),frame("REWARDS",loading=true))
        assertNull(analyzer.inferOutcomes(sample).steps.first().outcome)
        store.snapshot(sample,current.frames.single(),frame("REWARDS"))
        val candidate = OutcomeExtractor(sample,store,vision).review(0).candidates.first { it.automatic }
        assertTrue(candidate.corroborated)
    }

    @Test fun duplicateAfterAndNextBeforeCannotConfirmAnIcon() = runBlocking {
        val current = first.copy(frames=listOf("frame-0-500.jpg"), after="after-0-1100.jpg")
        val sample = raw.copy(steps=listOf(current,next))
        store.snapshot(sample, current.before, frame())
        store.snapshot(sample, current.after, frame(icon=true))
        store.snapshot(sample, next.before, frame(icon=true))
        store.snapshot(sample, current.frames.single(), frame())
        assertNull(analyzer.inferOutcomes(sample).steps.first().outcome)
        store.snapshot(sample, current.frames.single(), frame(icon=true))
        assertNotNull(analyzer.inferOutcomes(sample).steps.first().outcome)
    }
}
