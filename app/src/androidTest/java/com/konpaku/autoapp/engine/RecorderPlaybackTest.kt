package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.Surface
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.data.Game
import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step
import com.konpaku.autoapp.data.Store
import com.konpaku.autoapp.device.IGameDevice
import com.konpaku.autoapp.recorder.Analyzer
import com.konpaku.autoapp.recorder.Recorder
import com.konpaku.autoapp.vision.Vision
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** No game, external account, cloud service or elevated permissions are involved in these checks. */
class RecorderPlaybackTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.cacheDir, "player-test-" + UUID.randomUUID())
    private val store = Store(root)
    private val game = Game("example.game", "模拟游戏", 520, 320)
    private val vision = Vision(context)
    private val device = SimulatedDevice()
    private val x = 260
    private val y = 160

    private class SimulatedDevice : IGameDevice.Stub() {
        val frames = AtomicInteger()
        @Volatile var jpg: ByteArray? = null
        @Volatile var attached = true
        val actions = CopyOnWriteArrayList<Int>()
        override fun start(pkg: String, width: Int, height: Int, dpi: Int) = 3
        override fun stop() = Unit
        override fun destroy() = Unit
        override fun preview(surface: Surface?) = Unit
        override fun valid(pkg: String) = attached && pkg == "example.game"
        override fun localFrame(pkg: String) = frame()
        override fun frame(): ByteArray? { frames.incrementAndGet(); return jpg }
        override fun touch(action: Int, x: Int, y: Int, contact: Int): Boolean {
            actions.add(action)
            return attached
        }
    }

    private fun render(available: Boolean): ByteArray {
        val bitmap = Bitmap.createBitmap(game.width, game.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(15, 45, 60))
        val paint = Paint().apply { color = Color.WHITE }
        if (available) canvas.drawCircle(x.toFloat(), y.toFloat(), 30f, paint)
        else canvas.drawRect(220f, 153f, 300f, 167f, paint)
        val output = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 97, output)
        bitmap.recycle()
        return output.toByteArray()
    }

    @After fun cleanup() {
        vision.close()
        root.deleteRecursively()
    }

    @Test fun markingATapSurvivesAnalysisWithoutASecondGesture() = runBlocking {
        withTimeout(30_000) {
            device.jpg = render(true)
            val recorder=Recorder(game,device,store)
            recorder.start()
            assertEquals(0,recorder.flagLastTap())
            while(device.frames.get()<2) delay(30)
            recorder.touch(0,x,y,0)
            delay(60)
            recorder.touch(1,x,y,0)
            assertEquals(1,recorder.flagLastTap())
            assertEquals(1,recorder.flagLastTap())
            val raw=recorder.finish("标记")
            val analyzed=Analyzer(vision,store).analyze(raw)
            assertTrue(analyzed.steps.single().reviewHint!=null)
            assertEquals(raw,store.raw(raw))
        }
    }

    @Test fun captureAnalyzeBranchRepeatAndStop() = runBlocking {
        withTimeout(60_000) {
            device.jpg = render(true)
            val recorder = Recorder(game, device, store)
            recorder.start()
            while (device.frames.get() < 2) delay(30)
            recorder.touch(0, x, y, 0)
            delay(60)
            recorder.touch(1, x, y, 0)
            val raw = recorder.finish("奖励")
            assertTrue(store.file(raw, raw.steps.single().before).length() > 0)
            assertTrue(store.file(raw, raw.steps.single().after).length() > 0)
            val analyzed = Analyzer(vision, store).analyze(raw)
            val tap = analyzed.steps.single().copy(kind = Kind.TAP_IMAGE, text = "")
            val skipped = "already.jpg"
            store.snapshot(raw, skipped, render(false))
            val branch = Step(
                "领取或跳过", Kind.IF, image = tap.image, otherwiseImage = skipped,
                yes = listOf(tap), no = emptyList(), timeoutMs = 2500
            )
            val daily = analyzed.copy(steps = listOf(branch))
            store.save(daily)
            val player = Player(device, vision, store, onPause = { error(it) })
            player.play(store.scripts().single(), rounds = 2)
            assertEquals(listOf(0, 1, 0, 1), device.actions.filter { it != 3 })
            device.actions.clear()
            device.jpg = render(false)
            player.play(daily)
            assertTrue(device.actions.none { it == 0 })
            assertEquals(raw, store.raw(daily))
        }
    }

    @Test fun missingTargetAndLostDisplayNeverClick() = runBlocking {
        withTimeout(30_000) {
            val step = Step("目标", Kind.TAP_TEXT, text = "No such button", timeoutMs = 100)
            val script = Script(game, "异常", listOf(step))
            val reasons = CopyOnWriteArrayList<String>()
            val player = Player(device, vision, store, onPause = { reasons.add(it) })
            device.jpg = render(false)
            val job = async { player.play(script) }
            while (reasons.isEmpty()) delay(50)
            assertTrue(reasons.first(), reasons.first().contains("超时"))
            assertTrue(store.file(script, "failure.jpg").isFile)
            device.attached = false
            player.resume()
            while (reasons.size < 2) delay(50)
            assertTrue(reasons.last(), reasons.last().contains("虚拟屏"))
            player.stop()
            assertEquals("已停止", job.await())
            assertTrue(device.actions.isNotEmpty() && device.actions.all { it == 3 })
        }
    }

    @Test fun pauseReleasesHeldContact() = runBlocking {
        withTimeout(30_000) {
            val step = Step("长按", Kind.LONG_PRESS, x, y, durationMs = 5000, before = "start.jpg")
            val script = Script(game, "暂停", listOf(step))
            val frame = render(true)
            store.snapshot(script, "start.jpg", frame)
            device.jpg = frame
            val player = Player(device, vision, store, onPause = { error(it) })
            val job = async { player.play(script) }
            while (!device.actions.contains(0)) delay(20)
            player.pause()
            while (!device.actions.contains(3)) delay(20)
            player.stop()
            assertEquals("已停止", job.await())
            assertTrue(device.actions.none { it == 1 })
        }
    }
}
