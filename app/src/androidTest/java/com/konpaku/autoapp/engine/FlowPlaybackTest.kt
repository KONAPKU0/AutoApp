package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.Surface
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.Game
import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step
import com.konpaku.autoapp.data.Store
import com.konpaku.autoapp.device.IGameDevice
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Only synthetic images reach this device. Both scripts intentionally use the same asset name. */
class FlowPlaybackTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AutoApp
    private val root = File(app.cacheDir, "flow-${UUID.randomUUID()}")
    private val store = Store(root)
    private val game = Game("example.flow", "模拟游戏", 480, 320)
    private val device = object : com.konpaku.autoapp.device.SimulatedFrameDevice() {
        val taps = mutableListOf<Int>()
        var frameBytes = ByteArray(0)
        override fun start(pkg: String, width: Int, height: Int, dpi: Int): Int = error("Unexpected relaunch")
        override fun stop() = Unit
        override fun destroy() = Unit
        override fun preview(surface: Surface?) = Unit
        override fun valid(pkg: String) = pkg == game.pkg
        override fun localFrame(pkg: String) = frame()
        override fun frame() = frameBytes
        override fun touch(action: Int, x: Int, y: Int, contact: Int): Boolean {
            if (action == 0) taps.add(x)
            return true
        }
    }

    private fun segment(name: String) = Script(game, name, listOf(
        Step(name, Kind.TAP_IMAGE, image = "target.png", timeoutMs = 8_000)
    ))

    private fun Bitmap.png(): ByteArray = try {
        ByteArrayOutputStream().use {
            check(compress(Bitmap.CompressFormat.PNG, 100, it))
            it.toByteArray()
        }
    } finally {
        recycle()
    }

    @After fun cleanup() { root.deleteRecursively() }

    @Test fun pauseBetweenSegmentsPreservesOrderAssetsAndRepeatCounts() = runBlocking {
        withTimeout(30_000) {
            val launch = segment("启动")
            val event = segment("活动").copy(game = game.copy(name = "游戏别名"))
            val frame = Bitmap.createBitmap(480, 320, Bitmap.Config.ARGB_8888)
            val paint = Paint().apply { color = Color.WHITE }
            Canvas(frame).apply {
                drawColor(Color.rgb(26, 34, 40))
                drawCircle(80f, 160f, 16f, paint)
                drawRect(380f, 154f, 420f, 166f, paint)
            }
            store.snapshot(launch, "target.png", Bitmap.createBitmap(frame, 48, 128, 64, 64).png())
            store.snapshot(event, "target.png", Bitmap.createBitmap(frame, 368, 128, 64, 64).png())
            device.frameBytes = frame.png()
            val boundary = CompletableDeferred<Unit>()
            val player = Player(device, app.vision, store, onPause = { error(it) })
            val starts = mutableListOf<Triple<Int, String, Int>>()
            val job = async {
                player.playQueue(listOf(launch to 1, event to 2)) { index, script, rounds ->
                    starts.add(Triple(index, script.name, rounds))
                    if (index == 1) {
                        player.pause()
                        boundary.complete(Unit)
                    }
                }
            }
            boundary.await()
            player.awaitPaused()
            assertEquals(listOf(80), device.taps)
            assertEquals("已完成 1 轮", store.lastResult(launch))
            player.resume()
            assertEquals("已完成 2 段", job.await())
            assertEquals(listOf(Triple(0, "启动", 1), Triple(1, "活动", 2)), starts)
            assertEquals(listOf(80, 400, 400), device.taps)
            assertEquals("已完成 2 轮", store.lastResult(event))
            val log = store.file(event, "last-run.tsv").readLines()
            assertEquals(listOf("1", "2"), log.map { it.split('\t')[1] })
            assertTrue(log.all { it.endsWith("活动") })
        }
    }

    @Test fun stopStepEndsTheWholeQueue() = runBlocking {
        val stop = Script(game, "结束", listOf(Step("结束", Kind.STOP)))
        val next = segment("后续段")
        val started = mutableListOf<Int>()
        val result = Player(device, app.vision, store, onPause = { error(it) })
            .playQueue(listOf(stop to 2, next to 1)) { i, _, _ -> started.add(i) }
        assertEquals("脚本已结束", result)
        assertEquals(listOf(0), started)
        assertEquals(result, store.lastResult(stop))
        assertTrue(store.lastResult(next).isEmpty())
    }

    @Test fun manualScreenPausesAndStopNeverAdvances() = runBlocking {
        withTimeout(10_000) {
            // The device service returns an empty frame on a known authentication window.
            val login = segment("启动")
            val next = segment("后续段")
            val paused = CompletableDeferred<String>()
            val player = Player(device, app.vision, store, onPause = { paused.complete(it) })
            val started = mutableListOf<Int>()
            val job = async {
                player.playQueue(listOf(login to 1, next to 1)) { i, _, _ -> started.add(i) }
            }
            assertTrue(paused.await().contains("登录"))
            assertFalse(job.isCompleted)
            player.stop()
            assertEquals("已停止", job.await())
            assertEquals(listOf(0), started)
            assertTrue(device.taps.isEmpty())
            assertFalse(store.file(login, "failure.jpg").exists())
            assertTrue(store.lastResult(next).isEmpty())
        }
    }

    @Test fun incompatibleLaterSegmentRejectsBeforeAnySegmentStarts() = runBlocking {
        val first = segment("启动")
        val next = segment("活动")
        val invalid = listOf(
            next.copy(game = game.copy(pkg = "example.other")) to 1,
            next.copy(game = game.copy(width = 720)) to 1,
            next.copy(game = game.copy(height = 720)) to 1,
            next.copy(game = game.copy(dpi = 240)) to 1,
            next.copy(steps = emptyList()) to 1,
            next to 0
        )
        val player = Player(device, app.vision, store, onPause = { error(it) })
        for (tail in invalid) {
            val failure = runCatching {
                player.playQueue(listOf(first to 1, tail)) { _, _, _ -> error("Unexpected segment") }
            }.exceptionOrNull()
            assertTrue(failure is IllegalArgumentException)
        }
        assertTrue(device.taps.isEmpty())
    }
}
