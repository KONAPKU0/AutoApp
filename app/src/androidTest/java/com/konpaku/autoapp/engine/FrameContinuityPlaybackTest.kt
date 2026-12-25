package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.Surface
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.device.SimulatedFrameDevice
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** One PNG per state. Only the producer's session and frame number distinguish observations. */
class FrameContinuityPlaybackTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AutoApp
    private val root = File(app.cacheDir, "frames-" + UUID.randomUUID())
    private val store = Store(root)
    private val game = Game("example.frames", "Demo", 520, 320)
    private val area = Region(40, 40, 144, 144)
    private val tap = Step("Submit", Kind.TAP_IMAGE, image = "ready.png", region = area,
        outcome = Outcome(image = "receipt.png", region = area), onTimeout = TimeoutAction.STOP,
        clicks = ClickPlan(timeout = ReceiptTimeout.STOP), timeoutMs = 4_000)
    private val wait = Step("Ready", Kind.WAIT_IMAGE, image = tap.image, region = area,
        stableObservation = true, onTimeout = TimeoutAction.STOP, timeoutMs = 4_000)
    private val script = Script(game, "Frames", listOf(tap))

    private fun png(after: Boolean, full: Boolean): ByteArray {
        val bitmap = Bitmap.createBitmap(if (full) game.width else 64, if (full) game.height else 64,
            Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.rgb(24, 34, 46))
            val paint = Paint().apply { color = Color.WHITE }
            if (full) canvas.translate(60f, 60f)
            if (after) {
                canvas.drawRect(4f, 20f, 60f, 29f, paint)
                canvas.drawRect(4f, 35f, 60f, 44f, paint)
            } else canvas.drawCircle(32f, 32f, 22f, paint)
            return ByteArrayOutputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            }
        } finally { bitmap.recycle() }
    }

    @Before fun assets() {
        store.snapshot(script, "ready.png", png(false, false))
        store.snapshot(script, "receipt.png", png(true, false))
        store.save(script)
    }

    @After fun cleanup() { root.deleteRecursively() }

    private enum class Sequence { FRESH, REPEAT_FIRST, FROZEN, REBUILT }

    private inner class Screen(val before: Sequence, val after: Sequence = Sequence.FRESH) : SimulatedFrameDevice() {
        private val ready = png(false, true)
        private val receipt = png(true, true)
        var lookups = 0
        var receipts = 0
        var down = 0
        var up = 0
        override fun valid(pkg: String) = pkg == game.pkg
        override fun start(pkg: String, width: Int, height: Int, dpi: Int): Int = error("No launch")
        override fun stop() = Unit
        override fun preview(surface: Surface?) = Unit
        override fun destroy() = Unit
        override fun localFrame(pkg: String): ByteArray = error("Expected stamped capture")
        override fun frame(): ByteArray = error("Expected stamped capture")
        override fun snapshot(pkg: String, stamp: LongArray): ByteArray {
            val submitted = up > 0
            val read = if (submitted) ++receipts else ++lookups
            val mode = if (submitted) after else before
            val number = when (mode) {
                Sequence.FRESH, Sequence.REBUILT -> read
                Sequence.FROZEN -> 1
                Sequence.REPEAT_FIRST -> maxOf(1, read - 1)
            }
            stamp[0] = if (mode == Sequence.REBUILT && read > 1) 12L else 11L
            stamp[1] = (if (submitted) 100L else 0L) + number
            stamp[2] = stamp[1] * 10L
            stamp[3] = 0L
            return if (submitted) receipt else ready
        }

        override fun touch(action: Int, x: Int, y: Int, contact: Int): Boolean {
            if (action == 3) return true
            check(contact == 0 && x in 60..123 && y in 60..123)
            when (action) {
                0 -> check(++down == 1)
                1 -> check(down == 1 && ++up == 1)
                else -> error("Unexpected action $action")
            }
            return true
        }
    }

    private fun play(screen: Screen, step: Step = tap, expectRebuild: Boolean = false): String = runBlocking {
        withTimeout(30_000) {
            var paused = ""
            lateinit var player: Player
            player = Player(screen, app.vision, store, onPause = { paused = it; player.stop() })
            val result = player.play(script.copy(steps = listOf(step)))
            if (expectRebuild) assertTrue(paused, paused.contains("重建")) else assertEquals("", paused)
            result
        }
    }

    @Test fun repeatedFrameCannotAdvanceStableObservationButIdenticalFreshPixelsCan() {
        val screen = Screen(Sequence.REPEAT_FIRST)
        assertEquals("已完成 1 轮", play(screen, wait))
        assertEquals(3, screen.lookups)
        assertEquals(0, screen.down)
    }

    @Test fun bothTapAndResultWaitForFreshFrameNumbers() {
        val screen = Screen(Sequence.REPEAT_FIRST, Sequence.REPEAT_FIRST)
        assertEquals("已完成 1 轮", play(screen))
        assertEquals(3, screen.lookups)
        assertEquals(3, screen.receipts)
        assertEquals(1, screen.down)
        assertEquals(1, screen.up)
    }

    @Test fun stoppedProducerBeforeTouchHonorsLookupTimeout() {
        val screen = Screen(Sequence.FROZEN)
        val result = play(screen)
        assertTrue(result, result.contains("已停止") && result.contains("超时"))
        assertTrue(screen.lookups > 1)
        assertEquals(0, screen.down)
    }

    @Test fun stoppedProducerAfterOneReceiptHonorsReceiptTimeoutWithoutAnotherTap() {
        val screen = Screen(Sequence.FRESH, Sequence.FROZEN)
        assertEquals("结果超时 · 已按设置停止", play(screen))
        assertTrue(screen.receipts > 1)
        assertEquals(1, screen.down)
        assertEquals(1, screen.up)
    }

    @Test fun displayRecreatedBetweenLookupsCannotAuthorizeDown() {
        val screen = Screen(Sequence.REBUILT)
        assertEquals("已停止", play(screen, expectRebuild = true))
        assertEquals(0, screen.down)
    }

    @Test fun displayRecreatedBetweenReceiptsCannotCompleteOrRetriggerTap() {
        val screen = Screen(Sequence.FRESH, Sequence.REBUILT)
        assertEquals("已停止", play(screen, expectRebuild = true))
        assertEquals(1, screen.down)
        assertEquals(1, screen.up)
    }

    @Test fun manualResumeInsertionAndReceiptEditRequireTwoFramesFromOneSession() = runBlocking {
        withTimeout(30_000) {
            val source = script.copy(steps = listOf(wait))
            val point = requireNotNull(source.livePoint(0, wait, dispatched = false))
            val edit = requireNotNull(ReceiptPoint.at(script, tap, 0, requireNotNull(tap.outcome)))
            val checks = listOf<suspend (Screen) -> Unit>(
                { point.verifyLive(source, it, store, app.vision) },
                { verifyNext(source, 0, it, store, app.vision, manual = true) },
                { edit.verify(Outcome(image = wait.image, region = area), it, store, app.vision) }
            )
            for (mode in listOf(Sequence.FROZEN, Sequence.REBUILT, Sequence.FRESH)) {
                for (verify in checks) {
                    val screen = Screen(mode)
                    val failure = try {
                        verify(screen)
                        null
                    } catch (problem: IllegalStateException) { problem }
                    when (mode) {
                        Sequence.FROZEN -> assertTrue(failure.toString(), failure?.message?.contains("独立画面") == true)
                        Sequence.REBUILT -> assertTrue(failure.toString(), failure?.message?.contains("重建") == true)
                        else -> assertNull(failure)
                    }
                    assertEquals(2, screen.lookups)
                    assertEquals(0, screen.down)
                }
            }
        }
    }
}
