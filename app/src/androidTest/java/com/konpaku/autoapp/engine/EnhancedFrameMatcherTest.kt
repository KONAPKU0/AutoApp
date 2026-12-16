package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.vision.Label
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Exercise the same dispatch and asset loader as the player. No virtual display or touches. */
class EnhancedFrameMatcherTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val vision = (context.applicationContext as AutoApp).vision
    private val root = File(context.cacheDir, "matcher-" + UUID.randomUUID())
    private val store = Store(root)
    private val game = Game("demo.matcher", "Demo", 480, 240)
    private val frame = Bitmap.createBitmap(game.width, game.height, Bitmap.Config.ARGB_8888)

    @After fun cleanup() {
        frame.recycle()
        root.deleteRecursively()
    }

    @Test fun changedBadgeRequiresMaskForTapBranchWaitAndCompletion() {
        val area = Region(16, 0, 144, 128)
        val filters = Enhancement(gray = true, mask = MaskGrid.empty.rectangle(.65f, 0f, 1f, 1f).encode())
        val button = Step("Open", Kind.TAP_IMAGE, x = 54, y = 62, image = "icon.png",
            region = area, threshold = .96f, enhance = filters, templateBox = Region(32, 32, 128, 96))
        val outcome = Outcome(image = button.image, region = area, threshold = button.threshold, enhance = filters)
        val branch = button.copy(kind = Kind.IF, otherwiseText = "Offline", templateBox = null)
        val script = Script(game, "Check", listOf(button, branch))
        val matcher = FrameMatcher(script, store, vision)
        val paint = Paint()
        val canvas = Canvas(frame)
        fun draw(badge: Int, base: Int = Color.BLUE) {
            canvas.drawColor(Color.BLACK)
            canvas.drawRect(32f, 32f, 128f, 96f, paint.apply { color = base })
            canvas.drawCircle(58f, 64f, 17f, paint.apply { color = Color.WHITE })
            canvas.drawRect(101f, 44f, 120f, 78f, paint.apply { color = badge })
        }
        draw(Color.WHITE)
        val template = Bitmap.createBitmap(frame, 32, 32, 96, 64)
        try {
            ByteArrayOutputStream().use {
                check(template.compress(Bitmap.CompressFormat.PNG, 100, it))
                store.snapshot(script, button.image, it.toByteArray())
            }
        } finally { template.recycle() }

        draw(Color.RED)
        assertNull(matcher.find(button.copy(enhance = Enhancement()), frame, emptyList()))
        assertFalse(matcher.arrived(outcome.copy(enhance = Enhancement()), frame, emptyList()))
        assertEquals(Hit(54, 62), matcher.find(button, frame, emptyList()))
        assertEquals(Rect(32, 32, 128, 96), matcher.evidence?.box)
        assertTrue(matcher.arrived(outcome, frame, emptyList()))
        assertTrue(requireNotNull(matcher.find(branch, frame, emptyList())).positive)
        val wait = button.copy(kind = Kind.WAIT_IMAGE, templateBox = null)
        assertNotNull(matcher.find(wait, frame, emptyList()))
        val inherited = requireNotNull(button.resultMarker(wait))
        assertTrue(matcher.arrived(inherited, frame, emptyList()))

        val offline = listOf(Label("Offline", Rect(42, 36, 112, 58), .99f))
        assertTrue(runCatching { matcher.find(branch, frame, offline) }.isFailure)
        draw(Color.GRAY, Color.DKGRAY)
        assertNull(matcher.find(button, frame, emptyList()))
        assertFalse(matcher.arrived(outcome, frame, emptyList()))
        assertFalse(requireNotNull(matcher.find(branch, frame, offline)).positive)
    }

    @Test fun enhancedOcrCanReadLocalPixelsWhenTheFullFrameLabelsAreEmpty() {
        frame.eraseColor(Color.BLACK)
        Canvas(frame).drawText("REWARDS", 145f, 160f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 36f
        })
        val filters = Enhancement(scale = 2, gray = true)
        val bounds = Region(120, 104, 360, 184)
        val target = Step("Read", Kind.TAP_TEXT, text = "REWARDS", region = bounds, enhance = filters)
        val outcome = Outcome(text = target.text, region = bounds, enhance = filters)
        val branch = target.copy(kind = Kind.IF, otherwiseText = "Offline")
        val matcher = FrameMatcher(Script(game, "Check", listOf(branch)), store, vision)
        // Deliberately omit full-frame OCR. Only an independent enhanced crop can succeed.
        assertNull(matcher.find(target.copy(enhance = Enhancement()), frame, emptyList()))
        assertFalse(matcher.arrived(outcome.copy(enhance = Enhancement()), frame, emptyList()))
        val hit = requireNotNull(matcher.find(target, frame, emptyList()))
        assertTrue(hit.x in 145..340 && hit.y in 128..170)
        assertTrue(requireNotNull(matcher.find(branch, frame, emptyList())).positive)
        assertTrue(matcher.arrived(outcome, frame, emptyList(), beforeTap = true))
        val wait = target.copy(kind = Kind.WAIT_TEXT)
        assertTrue(matcher.arrived(requireNotNull(target.resultMarker(wait)), frame, emptyList()))
        assertNull(matcher.find(target.copy(region = Region(0, 0, 100, 90)), frame, emptyList()))
    }
}
