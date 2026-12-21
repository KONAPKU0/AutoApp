package com.konpaku.autoapp.vision

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.data.Enhancement
import com.konpaku.autoapp.data.MaskGrid
import com.konpaku.autoapp.data.Region
import org.junit.Assert.*
import org.junit.Test

/** A synthetic icon drawn on independently animated artwork. No display, OCR or game needed. */
class IconOptimizerTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val box = Region(36, 36, 124, 104)
    private val search = Region(0, 0, 288, 144)

    private fun scene(background: Int, dx: Int = 0, disabled: Boolean = false, duplicate: Boolean = false): Bitmap {
        val bitmap = Bitmap.createBitmap(288, 144, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(background)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        // Both hues and contours change behind the translucent rim, independently of the icon.
        if (background != Color.BLACK) {
            paint.color = Color.argb(90, 245, 142, 98)
            canvas.drawCircle((58 - dx * 3).toFloat(), (57 + dx).toFloat(), 41f, paint)
        }
        fun draw(x: Float) {
            paint.color = Color.argb(73, 110, 160, 227)
            canvas.drawCircle(x, 70f, 32f, paint)
            paint.color = if (disabled) Color.DKGRAY else Color.rgb(37, 76, 187)
            canvas.drawCircle(x, 70f, 29f, paint)
            paint.color = if (disabled) Color.GRAY else Color.rgb(246, 179, 34)
            canvas.drawRect(x-17f, 55f, x+16f, 83f, paint)
            paint.color = if (disabled) Color.WHITE else Color.rgb(80, 27, 77)
            canvas.drawCircle(x-5f, 65f, 7f, paint)
            canvas.drawRect(x+7f, 67f, x+13f, 81f, paint)
        }
        draw(80f + dx)
        if (duplicate) draw(218f)
        return bitmap
    }

    @Test fun stationaryIconWithChangingBackgroundAndShiftIsUniqueAndColorChecked() {
        val source = scene(Color.BLACK)
        val a = scene(Color.rgb(150, 100, 76), dx = 3)
        val b = scene(Color.rgb(85, 157, 101), dx = -2)
        val live = scene(Color.rgb(125, 61, 151), dx = 11)
        val duplicate = scene(Color.BLACK, duplicate = true)
        val disabled = scene(Color.BLACK, disabled = true)
        val template = Bitmap.createBitmap(source, 36, 36, 88, 68)
        try {
            Vision(context).use { vision ->
                val profile = requireNotNull(vision.optimizeIcon(source, box, listOf(a,b), search))
                assertEquals(3, profile.scores.size)
                assertTrue(profile.unique && profile.settings.weighted)
                assertTrue(MaskGrid.decode(profile.settings.mask).percent in 30..75)
                assertTrue(profile.scores.min() >= .90f)
                assertTrue(profile.originalScores.min() < profile.scores.min())
                val hit = requireNotNull(vision.matchEnhanced(live, template, null, profile.settings))
                assertEquals(Rect(47,36,135,104), hit.box)
                assertTrue(hit.score >= .90f && hit.score - hit.secondScore >= .055f)
                assertNull(vision.matchEnhanced(duplicate, template, null, profile.settings))
                assertNull(vision.optimizeIcon(duplicate, box, emptyList(), search))
                assertTrue((vision.matchEnhanced(disabled, template, null, profile.settings)?.score ?: 0f) < .85f)
                assertNull(vision.optimizeIcon(source, box, listOf(a), search, Enhancement(autoMaskDisabled = true)))
                assertTrue(!source.isRecycled && !a.isRecycled && !b.isRecycled)
            }
        } finally {
            listOf(source, a, b, live, duplicate, disabled, template).forEach { it.recycle() }
        }
    }

    @Test fun oneFrameCanSuggestAnOutlineButNotFromBlankArtwork() {
        val source = scene(Color.BLACK)
        try {
            Vision(context).use { vision ->
                val profile = requireNotNull(vision.optimizeIcon(source, box, emptyList(), search))
                assertTrue(profile.settings.mask.isNotEmpty())
                assertEquals(1, profile.scores.size)
                source.eraseColor(Color.BLACK)
                assertNull(vision.optimizeIcon(source, box, emptyList(), search))
            }
        } finally { source.recycle() }
    }
}
