package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.Surface
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.device.IGameDevice
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

/** Real matcher and player, isolated synthetic assets and a display stub that cannot send input. */
class SharedGroupDeviceTest {
    @Test fun linkedImageSwitchesOnlyAfterPublishingAndRevertsWithHistory() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AutoApp
        val root = File(app.cacheDir, "public-group-${UUID.randomUUID()}")
        val store = Store(root)
        val game = Game("example.shared", "Demo", 480, 288)
        val screen = Bitmap.createBitmap(game.width, game.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(screen)
        canvas.drawColor(Color.DKGRAY)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        for (x in listOf(112f, 368f)) {
            paint.color = if (x == 112f) Color.YELLOW else Color.CYAN
            canvas.drawCircle(x, 144f, 30f, paint)
            paint.color = Color.BLUE
            canvas.drawRect(x-12f, 128f, x+4f, 150f, paint)
        }
        fun Bitmap.png() = ByteArrayOutputStream().use {
            check(compress(Bitmap.CompressFormat.PNG, 100, it))
            it.toByteArray()
        }
        val frame = screen.png()
        val touches = mutableListOf<Pair<Int, Int>>()
        val device = object : com.konpaku.autoapp.device.SimulatedFrameDevice() {
            override fun start(pkg: String, width: Int, height: Int, dpi: Int): Int = error("unexpected launch")
            override fun stop() = Unit
            override fun destroy() = Unit
            override fun preview(surface: Surface?) = Unit
            override fun valid(pkg: String) = pkg == game.pkg
            override fun localFrame(pkg: String) = frame()
            override fun frame() = frame
            override fun touch(action: Int, x: Int, y: Int, contact: Int): Boolean {
                if (action == 1) touches += x to y
                return true
            }
        }
        fun icon(x: Int) = Step("图标", Kind.TAP_IMAGE, x = x, y = 144, before = "scene.png",
            image = "icon$x.png", templateBox = Region(x-36,108,x+36,180),
            region = Region(x-80,64,x+80,224), verifyResult = false)
        val source = Script(game, "入口", listOf(icon(112)), shared = true)
        val next = source.copy(steps = listOf(icon(368)))
        val target = Script(game, "日常", listOf(Step("占位", Kind.WAIT_TEXT, text = "Demo", enabled = false)))
        suspend fun play(x: Int) {
            val current = store.scripts().single { it.id == target.id }
            val player = Player(device, app.vision, store, onPause = { error(it) })
            touches.clear()
            assertEquals("已完成 1 轮", player.play(current))
            assertEquals(listOf(x to 144), touches)
        }
        try {
            store.snapshot(source, "scene.png", frame)
            for (x in listOf(112,368)) {
                val tile = Bitmap.createBitmap(screen,x-36,108,72,72)
                try { store.snapshot(source, "icon$x.png", tile.png()) } finally { tile.recycle() }
            }
            store.save(source)
            store.save(target)
            store.insertGroup(target,source,0)
            store.save(next)
            withTimeout(45_000) {
                play(112)
                store.publish(store.publication(next), setOf(0))
                play(368)
                store.undoPublication(next)
                play(112)
            }
        } finally {
            screen.recycle()
            root.deleteRecursively()
        }
    }
}
