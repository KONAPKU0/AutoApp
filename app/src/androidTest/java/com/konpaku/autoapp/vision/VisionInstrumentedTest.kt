package com.konpaku.autoapp.vision

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tests use private, generated fixtures. No game frame or network call is needed. */
class VisionInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun report(message: String) {
        instrumentation.sendStatus(2, Bundle().apply { putString("stream", "\n$message\n") })
    }

    @Test fun offlineFourLanguageOcr() {
        Vision(instrumentation.targetContext).use { vision ->
            val start = SystemClock.elapsedRealtime()
            val results = vision.selfTest()
            val end = SystemClock.elapsedRealtime()
            report("PP-OCRv5 ${end - start} ms (cold) · " +
                results.entries.joinToString { (expected, actual) -> "$expected -> $actual" })
            assertEquals(4, results.size)
            results.forEach { (expected, actual) -> assertEquals(expected, actual) }

            // Exercise the same native sessions with a larger screen and smaller type.
            val image = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(image)
                canvas.drawColor(Color.rgb(18, 43, 53))
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    textSize = 32f
                    color = Color.WHITE
                }
                results.keys.forEachIndexed { i, text ->
                    canvas.drawText(text, 100f + i * 240, 100f + i * 130, paint)
                }
                val warmStart = SystemClock.elapsedRealtime()
                val labels = vision.read(image)
                val elapsed = SystemClock.elapsedRealtime() - warmStart
                report("1280 × 720 warm OCR ${elapsed} ms · " +
                    labels.joinToString { "${it.text} (${it.score})" })
                assertTrue(labels.isNotEmpty())
                assertTrue(labels.all { it.score in 0.5f..1f && Rect(0, 0, 1280, 720).contains(it.box) })
                val cache = LineCache()
                val first = vision.readFrame(image,cache)
                assertTrue(cache.size>0)
                assertEquals(first,vision.readFrame(image,cache))
                canvas.drawColor(Color.rgb(18,43,53))
                canvas.drawText("修改文字",100f,100f,paint)
                assertTrue(vision.readFrame(image,cache).none { it.text in results.keys })
                cache.clear()
                vision.releaseWorkBuffers()
                assertTrue(vision.read(image).isNotEmpty())
            } finally {
                image.recycle()
            }
        }
    }

    @Test fun templateRespectsRegionAndTexture() {
        val bitmap = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.DKGRAY)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            canvas.drawCircle(190f, 120f, 19f, paint)
            Vision(instrumentation.targetContext).use { vision ->
                val target = vision.cropTarget(bitmap, 190, 120)
                val blank = vision.cropTarget(bitmap, 0, 0)
                try {
                    val hit = requireNotNull(vision.match(bitmap, target, Rect(100, 40, 320, 240)))
                    assertEquals(190, hit.box.centerX())
                    assertEquals(120, hit.box.centerY())
                    assertTrue(hit.score > .99f)
                    assertNull(vision.match(bitmap, target, Rect(0, 0, 48, 24)))
                    assertNull(vision.match(bitmap, blank))
                    paint.color = Color.rgb(30, 30, 40)
                    canvas.drawCircle(190f, 120f, 19f, paint)
                    val disabled = vision.match(bitmap, target)
                    assertTrue(disabled == null || disabled.score < .84f)
                } finally {
                    target.recycle()
                    blank.recycle()
                }
            }
        } finally {
            bitmap.recycle()
        }
    }
}
