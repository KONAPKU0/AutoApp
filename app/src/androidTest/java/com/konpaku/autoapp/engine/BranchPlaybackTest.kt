package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.view.Surface
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.FlowPart
import com.konpaku.autoapp.data.FlowPlan
import com.konpaku.autoapp.data.Game
import com.konpaku.autoapp.data.BranchAction
import com.konpaku.autoapp.data.BranchExit
import com.konpaku.autoapp.data.ImageMarker
import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Region
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step
import com.konpaku.autoapp.data.Store
import com.konpaku.autoapp.device.IGameDevice
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** A switch with two possible enabled indicators. Templates and frames are generated in memory. */
class BranchPlaybackTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.cacheDir, "switch-" + UUID.randomUUID())
    private val store = Store(root)
    private val vision = (context.applicationContext as AutoApp).vision
    private val game = Game("example.switches", "Demo", 520, 320)
    private val primary = Region(40, 40, 144, 144)
    private val secondary = Region(360, 40, 464, 144)
    private val exit = Region(200, 180, 304, 284)
    private val alternate = ImageMarker("secondary.png", secondary)
    private val tap = Step("Enable", Kind.TAP_IMAGE, image = "off.png", region = primary)
    private val checkOn = Step("Verify", Kind.WAIT_IMAGE, image = "on.png", region = primary, alternate = alternate)
    private val branch = Step(
        "Check switch", Kind.IF, image = tap.image, otherwiseImage = checkOn.image, region = primary,
        yes = listOf(tap, checkOn), no = listOf(checkOn.copy(name = "Already enabled")), alternate = alternate
    )
    private val script = Script(game, "Switch", listOf(
        branch,
        Step("Exit", Kind.TAP_IMAGE, image = "exit.png", region = exit),
        Step("Verify home", Kind.WAIT_IMAGE, image = "start.png", region = primary)
    ))

    @After fun cleanup() { root.deleteRecursively() }

    private fun render(width: Int, height: Int, block: (Canvas) -> Unit): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.rgb(24, 28, 40))
            block(canvas)
            return ByteArrayOutputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun icon(canvas: Canvas, name: String, x: Int, y: Int) {
        val paint = Paint().apply { color = Color.WHITE }
        val random = kotlin.random.Random(name.hashCode())
        repeat(64) { i ->
            val left = (x + (i % 8) * 8).toFloat()
            val top = (y + (i / 8) * 8).toFloat()
            if (random.nextBoolean()) canvas.drawRect(left, top, left + 8, top + 8, paint)
        }
    }

    private fun assets() {
        for (key in listOf("off", "on", "secondary", "exit", "start")) {
            store.snapshot(script, "$key.png", render(64, 64) { icon(it, key, 0, 0) })
        }
        store.save(script)
    }

    private fun screen(vararg icons: Pair<String, Region>) = render(game.width, game.height) { canvas ->
        for ((key, area) in icons) icon(canvas, key, area.left + 20, area.top + 20)
    }

    @Test fun enableAndReturn() = play(enabled = false, useSecond = false)
    @Test fun skipAndReturn() = play(enabled = true, useSecond = false)
    @Test fun verifyClickUsingAlternateMarker() = play(enabled = false, useSecond = true)
    @Test fun skipUsingAlternateMarker() = play(enabled = true, useSecond = true)

    private fun play(enabled: Boolean, useSecond: Boolean) {
        assets()
        val pages = buildList {
            if (!enabled) add(Page(screen("off" to primary, "exit" to exit), primary))
            val marker = if (useSecond) "secondary" to secondary else "on" to primary
            add(Page(screen(marker, "exit" to exit), exit))
            add(Page(screen("start" to primary), null))
        }
        val device = FakeDevice(game.pkg, pages)
        val visited = mutableListOf<String>()
        val player = Player(device, vision, store,
            onProgress = { _, _, name -> visited += name },
            onPause = { error("Unexpected pause ($enabled, $useSecond): $it") })
        val result = runBlocking { withTimeout(60_000) { player.play(store.scripts().single()) } }
        assertEquals("已完成 1 轮", result)
        assertEquals(if (enabled) 1 else 2, device.taps)
        assertEquals(enabled, "Already enabled" in visited)
        assertEquals(!enabled, "Enable" in visited)
        assertTrue(device.recheckedHome)
        assertEquals("Verify home", visited.last())
        val branchEvent = store.file(store.scripts().single(),"last-run.tsv").readLines().single { "\tBRANCH\t" in it }
        assertTrue(branchEvent.endsWith(if (enabled) "Already enabled" else "Enable"))
    }

    @Test fun explicitDelayedEmptyBranchEndsAllRoundsWithoutFollowingTap() {
        assets()
        val state = branch.copy(no = emptyList(), noExit = BranchExit(BranchAction.DELAY,15))
        val sample = script.copy(steps = listOf(state) + script.steps.drop(1))
        val device = FakeDevice(game.pkg,listOf(Page(screen("on" to primary,"exit" to exit),null)))
        val player = Player(device, vision, store,onPause={ error(it) })
        val result = runBlocking { withTimeout(60_000) { player.play(sample,3) } }
        assertTrue(result,result.contains("延迟重查"))
        assertEquals(15,player.branchReport?.exit?.minutes)
        assertEquals(0,device.taps)
    }

    @Test fun repeatedTemplateReceivesDistinctLoopParametersAtPlayback() {
        assets()
        val cycle = listOf(tap,checkOn,script.steps[1],Step("Ready",Kind.WAIT_IMAGE,image="off.png",region=primary))
        val template = script.copy(steps=listOf(Step("Repeat",Kind.LOOP,yes=cycle,parameter="rounds")))
        store.save(template)
        val plan = FlowPlan(game,"Plan",parts=listOf(
            FlowPart(template.id,arguments=mapOf("rounds" to "1")),
            FlowPart(template.id,arguments=mapOf("rounds" to "2"))))
        val off = screen("off" to primary, "exit" to exit)
        val on = screen("on" to primary, "exit" to exit)
        val device = FakeDevice(game.pkg,buildList {
            repeat(3) { add(Page(off,primary)); add(Page(on,exit)) }
            add(Page(off,null))
        })
        val player = Player(device,vision,store,onProgress={ _,_,_ -> },onPause={error(it)})
        val calls = mutableListOf<Int>()
        runBlocking {
            withTimeout(60_000) {
                player.playQueue(plan.queue(store.scripts())) { _,_,_ -> calls += device.taps }
            }
        }
        assertEquals(listOf(0,2),calls)
        assertEquals(6,device.taps)
        assertEquals(template,store.scripts().single())
    }

    @Test fun missingEvidenceDoesNotSelectTheNegativeBranch() {
        assets()
        val frame = Bitmap.createBitmap(game.width, game.height, Bitmap.Config.ARGB_8888)
        try {
            frame.eraseColor(Color.DKGRAY)
            assertNull(FrameMatcher(script, store, vision).find(branch, frame, emptyList()))
        } finally { frame.recycle() }
    }

    @Test fun twoVisibleStatesAreAmbiguous() {
        assets()
        val frame = Bitmap.createBitmap(game.width, game.height, Bitmap.Config.ARGB_8888)
        try {
            frame.eraseColor(Color.rgb(24, 28, 40))
            val canvas = Canvas(frame)
            icon(canvas, "off", primary.left + 20, primary.top + 20)
            icon(canvas, "secondary", secondary.left + 20, secondary.top + 20)
            assertThrows(IllegalStateException::class.java) {
                FrameMatcher(script, store, vision).find(branch, frame, emptyList())
            }
        } finally { frame.recycle() }
    }

    private data class Page(val bytes: ByteArray, val target: Region?)

    private class FakeDevice(private val pkg: String, private val pages: List<Page>) : com.konpaku.autoapp.device.SimulatedFrameDevice() {
        var taps = 0
        var recheckedHome = false
        private var down = false

        override fun valid(pkg: String) = this.pkg == pkg
        override fun start(pkg: String, width: Int, height: Int, dpi: Int) = 2
        override fun stop() = Unit
        override fun preview(surface: Surface?) = Unit
        override fun destroy() = Unit
        override fun localFrame(pkg: String) = frame()
        override fun frame(): ByteArray {
            if (taps == pages.lastIndex) recheckedHome = true
            return pages[taps].bytes
        }

        override fun touch(action: Int, x: Int, y: Int, contact: Int): Boolean {
            if (action == 3) { down = false; return true }
            val area = checkNotNull(pages[taps].target) { "Unexpected tap after returning home" }
            val box = Rect(area.left + 20, area.top + 20, area.right - 20, area.bottom - 20)
            check(contact == 0 && box.contains(x, y)) { "Expected $box, got ($x,$y)" }
            when (action) {
                0 -> { check(!down); down = true }
                1 -> { check(down); down = false; taps++ }
                else -> error("Unexpected action $action")
            }
            return true
        }
    }
}
