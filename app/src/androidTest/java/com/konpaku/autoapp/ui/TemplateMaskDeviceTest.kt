package com.konpaku.autoapp.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.sameIconPage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class TemplateMaskDeviceTest {
    private val host = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AutoApp
    private val game = Game("sample.icons", "Demo", 512, 240)
    private val box = Region(36, 36, 124, 104)

    private fun iconFrame(background: Int): Bitmap {
        val image = Bitmap.createBitmap(game.width, game.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        canvas.drawColor(Color.BLACK)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = Color.GRAY
        // Fixed page chrome outside the icon, on both sides of the screen.
        for (y in 14..224 step 30) canvas.drawRect(174f, y.toFloat(), 500f, y + 3f, paint)
        paint.color = background
        canvas.drawRect(20f, 20f, 138f, 115f, paint)
        paint.color = Color.rgb(37, 76, 187)
        canvas.drawCircle(80f, 70f, 29f, paint)
        paint.color = Color.rgb(246, 179, 34)
        canvas.drawRect(63f, 55f, 96f, 83f, paint)
        paint.color = Color.rgb(80, 27, 77)
        canvas.drawCircle(75f, 65f, 7f, paint)
        canvas.drawRect(87f, 67f, 93f, 81f, paint)
        return image
    }

    @Test fun draftCropUsesRelatedFramesAndRejectsAnAlreadyVisibleResult() = runBlocking {
        val step = Step("Icon", x = 85, y = 68, before = "before-1.jpg", delayMs = 500)
        val previous = Step("Previous", before = "before-0.jpg", after = "after-0.png")
        val script = Script(game, "Demo", listOf(previous, step))
        val source = iconFrame(Color.BLACK)
        val sample = iconFrame(Color.rgb(150, 100, 76))
        fun save(file: String, bitmap: Bitmap) {
            val bytes = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes)
            host.store.snapshot(script, file, bytes.toByteArray())
        }
        try {
            save(previous.after, sample)
            save(step.before, source)
            assertTrue(sameIconPage(source, sample, box))
            sample.eraseColor(Color.WHITE)
            assertFalse(sameIconPage(source, sample, box))
            val replacement = validateCrop(host, script, step, source, box, false)
            val raw = RecognitionRule.target(step).withImage(replacement, box)
            val rule = raw.analyzeTemplate(host, script, 1, false, true, source)
            val report = requireNotNull(rule.maskReport)
            assertTrue(report.describes(rule))
            assertEquals(2, report.scores.size)
            assertEquals(2, report.original.size)
            assertTrue(rule.enhance.weighted && rule.enhance.mask.isNotEmpty())
            assertEquals(step.x, rule.applyTarget(step).x)
            assertFalse(host.store.file(script, replacement.name).exists())
            val rejected = runCatching { raw.analyzeTemplate(host, script, 1, true, true, source) }
            assertTrue(rejected.isFailure)
            assertFalse(source.isRecycled)
        } finally {
            source.recycle()
            sample.recycle()
            host.store.delete(script)
        }
    }
}
