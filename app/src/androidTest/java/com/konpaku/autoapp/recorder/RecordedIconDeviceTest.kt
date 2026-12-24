package com.konpaku.autoapp.recorder

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.ai.AssistOptions
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.FrameMatcher
import com.konpaku.autoapp.vision.Vision
import com.konpaku.autoapp.vision.bestIcon
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** No injected input. A non-centred touch on a fixed icon in front of moving scenery. */
class RecordedIconDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val vision = Vision(context)
    private val root = File(context.cacheDir, "icon-${UUID.randomUUID()}")
    private val store = Store(root)
    private val game = Game("demo.local", "Demo", 512, 288)
    private val tap = Step("按钮", x = 261, y = 142, before = "before-0.jpg", verifyResult = false)
    private val script = Script(game, "图标", listOf(tap))

    @Test fun unseenRivalOrDisappearingTargetRejectsTheWholeChoice() {
        fun render(color:Int):Bitmap {
            val data=frame(color,100).jpeg
            return requireNotNull(BitmapFactory.decodeByteArray(data,0,data.size,
                BitmapFactory.Options().apply { inMutable=true }))
        }
        val source=render(Color.rgb(28,42,100))
        val trained=render(Color.rgb(17,167,79))
        val validation=render(Color.rgb(231,58,28))
        val repeated=render(Color.rgb(231,58,28))
        val blank=render(Color.rgb(231,58,28))
        val area=Region(80,48,442,240)
        try {
            assertNull(vision.bestIcon(source,tap.x,tap.y,listOf(source,source),scope=area))
            val valid=requireNotNull(vision.bestIcon(source,tap.x,tap.y,listOf(validation,trained),scope=area))
            assertEquals(3,valid.profile.scores.size)
            assertTrue(valid.profile.method.contains("独立验证"))
            assertEquals(area,valid.search)
            assertTrue(valid.profile.minLead>.055f)
            val rival=Bitmap.createBitmap(validation,197,90,116,108)
            try { Canvas(repeated).drawBitmap(rival,309f,90f,null) } finally { rival.recycle() }
            Canvas(blank).drawRect(236f,124f,277f,165f,Paint().apply { color=Color.BLACK })
            for (bad in listOf(repeated,blank)) {
                val samples=listOf(bad,trained)
                assertNull(vision.bestIcon(source,tap.x,tap.y,samples,scope=area))
                assertNull(vision.recordedIcon(game,tap,source,samples,true,area))
            }
        } finally { listOf(source,trained,validation,repeated,blank).forEach { it.recycle() } }
    }

    @After fun cleanup() {
        vision.close()
        root.deleteRecursively()
    }

    private fun frame(color: Int, time: Long, dx: Int = 0): CapturedFrame {
        val bitmap = Bitmap.createBitmap(game.width, game.height, Bitmap.Config.ARGB_8888)
        try {
            val paint = Paint()
            Canvas(bitmap).apply {
                drawColor(Color.rgb(27, 31, 35))
                paint.color = color
                drawRect(160f, 83f, 360f, 205f, paint)
                translate(256f + dx, 144f)
                paint.color = Color.rgb(10, 21, 40)
                drawCircle(0f, 0f, 21f, paint)
                paint.color = Color.rgb(247, 187, 21)
                drawCircle(0f, 0f, 17f, paint)
                paint.color = Color.rgb(16, 51, 129)
                drawCircle(0f, 0f, 12f, paint)
                paint.color = Color.WHITE
                drawCircle(-4f, -2f, 5f, paint)
                drawRect(3f, 1f, 9f, 6f, paint)
            }
            val out = ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
            return CapturedFrame(time, out.toByteArray(), IntArray(40))
        } finally { bitmap.recycle() }
    }

    private fun assertMaskAndOffset(step: Step) {
        assertNotNull(step.templateBox)
        assertTrue(step.enhance.weighted)
        assertTrue(MaskGrid.decode(step.enhance.mask).covered > 0)
        val shifted = frame(Color.rgb(124, 54, 220), 3000, dx = 9).jpeg
        val bitmap = BitmapFactory.decodeByteArray(shifted, 0, shifted.size)
        try {
            val hit = requireNotNull(FrameMatcher(script, store, vision).find(step, bitmap, emptyList()))
            assertEquals(tap.x + 9, hit.x)
            assertEquals(tap.y, hit.y)
        } finally { bitmap.recycle() }
    }

    @Test fun generatedImageSurvivesNewBackgroundAndKeepsItsOffCenterTap() = runBlocking {
        val source = frame(Color.rgb(28, 42, 100), 2400)
        store.snapshot(script, tap.before, source.jpeg)
        val samples = IconSamples()
        samples.keep(0, listOf(frame(Color.rgb(17, 167, 79), 2050), frame(Color.rgb(231, 58, 28), 1000)))
        val analyzed = Analyzer(vision, store).analyze(script, samples)
        assertTrue(samples.take(0).isEmpty())
        store.save(analyzed)
        val saved = Store(root).scripts().single()
        assertMaskAndOffset(saved.steps.single())
        val unmasked = Analyzer(vision, store, autoMask = false).analyze(script)
        assertFalse(unmasked.steps.single().enhance.imageActive)
        val manual = unmasked.copy(steps = listOf(unmasked.steps.single().copy(manual = true)))
        assertEquals(manual, Analyzer(vision, store).analyze(manual))
        assertEquals(1, root.walkTopDown().count { it.extension == "jpg" })
    }

    @Test fun firstRecordingSelectsDistinctLocalFramesAndNeverExportsThem() = runBlocking {
        fun decode(time:Long,color:Int) = requireNotNull(captureSample(time,frame(color,time).jpeg,game,true))
        val samples=IconSamples()
        val source=decode(1250,Color.rgb(28,42,100))
        val green=Color.rgb(17,167,79)
        samples.offer(decode(100,Color.rgb(231,58,28)))
        samples.offer(decode(390,green))
        samples.offer(decode(670,green))
        samples.offer(decode(950,Color.rgb(28,42,100)))
        samples.offer(source)
        val selected=samples.drain(source,tap.x,tap.y)
        assertEquals(2,selected.size)
        samples.keep(0,selected)
        store.snapshot(script,tap.before,source.jpeg)
        val result=Analyzer(vision,store).analyze(script,samples)
        assertMaskAndOffset(result.steps.single())
        assertEquals(2,store.reviewSamples.forStep(result,result.steps.single()).size)
        assertEquals(1,root.walkTopDown().count { it.extension=="jpg" })
        assertNull(captureSample(100,source.jpeg,game.copy(width=1280),true))
    }

    @Test fun liveChoiceAndDeferredTemplateKeepTheSameVerifiedMask() = runBlocking {
        val advisor = LiveAdvisor(game, vision, AssistOptions(eachTap = true, mask = true, enhance = false))
        try {
            val source = frame(Color.rgb(28, 42, 100), 2400)
            val samples = listOf(frame(Color.rgb(17, 167, 79), 2050), frame(Color.rgb(231, 58, 28), 1000))
            val recording = script.copy(steps = listOf(tap, tap))
            for (i in recording.steps.indices) {
                advisor.clear()
                advisor.tap(i, tap, source, samples)
                val hint = withTimeout(30_000) { advisor.prompt.filterNotNull().first() }
                if (i == 0) advisor.choose(hint, hint.choices.single { it.template != null })
                else assertTrue(advisor.defer(hint))
            }
            val saved = advisor.selected(recording, store)
            assertMaskAndOffset(saved.steps.first())
            val deferred = saved.steps.last()
            val choice = requireNotNull(deferred.reviewHint).choices.single { it.image.isNotEmpty() }
            val selected = choice.applyTo(deferred)
            assertEquals(saved.steps.first().enhance, selected.enhance)
            assertMaskAndOffset(selected)
        } finally { advisor.stop() }
    }
}
