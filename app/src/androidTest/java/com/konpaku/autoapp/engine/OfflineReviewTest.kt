package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class OfflineReviewTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val vision = (context.applicationContext as AutoApp).vision
    private val root = File(context.cacheDir, "offline-" + UUID.randomUUID())
    private val store = Store(root)
    private val game = Game("demo.offline", "Demo", 480, 240)
    private val area = Region(40, 40, 144, 144)
    private val tap = Step("Open", Kind.TAP_IMAGE, image = "off.png", region = area,
        before = "before.png", after = "after.png", outcome = Outcome(image = "on.png", region = area, threshold = .92f))

    @After fun cleanup() { root.deleteRecursively() }

    private fun snapshots(script: Script, on: Boolean) {
        val frame = Bitmap.createBitmap(game.width, game.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(frame)
        val paint = Paint().apply { color = Color.WHITE }
        canvas.drawColor(Color.BLACK)
        val random = kotlin.random.Random(if (on) 42 else 57)
        repeat(64) { i ->
            val x = (56 + (i % 8) * 8).toFloat()
            val y = (56 + (i / 8) * 8).toFloat()
            if (random.nextBoolean()) canvas.drawRect(x, y, x + 8, y + 8, paint)
        }
        val crop = Bitmap.createBitmap(frame, 56, 56, 64, 64)
        fun save(name: String, image: Bitmap) = ByteArrayOutputStream().use {
            check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            store.snapshot(script, name, it.toByteArray())
        }
        try {
            save(if (on) "after.png" else "before.png", frame)
            save(if (on) "on.png" else "off.png", crop)
        } finally { crop.recycle(); frame.recycle() }
    }

    @Test fun comparesPreAndPostConditionsWithoutWritingOrTouchingTheDevice() = runBlocking {
        val script = Script(game, "Check", listOf(
            tap.copy(enabled = false),
            tap.copy(after = "before.png"),
            tap.copy(outcome = Outcome(image = "off.png", region = area)),
            tap.copy(manual = true),
            tap,
        ))
        snapshots(script, false)
        snapshots(script, true)
        store.save(script)
        val files = root.walkTopDown().filter { it.isFile }.toSet()
        val rows = mutableListOf<ReviewItem>()
        val plan = OfflineReview(script, store, vision).run { rows += it }
        assertEquals(listOf(ReviewStatus.SKIPPED, ReviewStatus.PROBLEM, ReviewStatus.PROBLEM,
            ReviewStatus.MATCHED, ReviewStatus.MATCHED), rows.map { it.status })
        assertTrue("操作前" in rows[2].detail)
        assertEquals(listOf(4), plan.proposals.map { it.index })
        assertEquals(Kind.WAIT_IMAGE, plan.applyTo(script, setOf(0)).steps.last().kind)
        assertEquals(files, root.walkTopDown().filter { it.isFile }.toSet())
        assertEquals(script, store.scripts().single())
    }

    @Test fun cancellationStopsBeforeTheNextStepAndCannotProduceAnApplicablePlan() = runBlocking {
        val script = Script(game, "Stop", listOf(tap.copy(enabled = false), tap))
        val rows = mutableListOf<ReviewItem>()
        var completed = false
        val task = launch {
            OfflineReview(script, store, vision).run {
                rows += it
                currentCoroutineContext().cancel()
            }
            completed = true
        }
        task.join()
        assertTrue(task.isCancelled)
        assertFalse(completed)
        assertEquals(listOf(0), rows.map { it.index })
    }
}
