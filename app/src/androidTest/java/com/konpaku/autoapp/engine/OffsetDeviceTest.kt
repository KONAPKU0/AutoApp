package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.Surface
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.device.IGameDevice
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Live Player and real OCR/template matching. No game assets, no device input. */
class OffsetDeviceTest {
    private val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AutoApp
    private val root=File(app.cacheDir,"shift-${UUID.randomUUID()}")
    private val store=Store(root)
    private val game=Game("example.offset","Demo",520,320)
    private val step=Step("打开任务",Kind.TAP_TEXT,230,250,text="TASKS",timeoutMs=1_650,
        region=Region(208,220,253,285),before="a.png",after="b.png",outcome=Outcome("INBOX"))
    private val script=Script(game,"test",listOf(step))
    private val icon=Region(75,225,125,275)
    @After fun cleanup() { root.deleteRecursively() }

    private fun frame(dx:Int=0, title:String="HOME", middle:String="MAIL",
                      button:String="TASKS", artwork:Boolean=false, duplicate:Boolean=false):ByteArray {
        val bmp=Bitmap.createBitmap(game.width,game.height,Bitmap.Config.ARGB_8888)
        try {
            val brush=Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize=46f
                color=Color.WHITE
                textAlign=Paint.Align.CENTER
            }
            Canvas(bmp).apply {
                drawColor(Color.rgb(24,34,46))
                drawText(title,260f,67f,brush)
                drawText(middle,260f,166f,brush)
                drawText(button,230f+dx,267f,brush)
                if (artwork) {
                    fun drawBadge(cx:Float) {
                        brush.color=Color.rgb(252,135,42)
                        drawCircle(cx,250f,22f,brush)
                        brush.color=Color.rgb(56,82,185)
                        drawCircle(cx-5,246f,12f,brush)
                        brush.color=Color.WHITE
                        drawCircle(cx+12,257f,6f,brush)
                    }
                    drawBadge(100f+dx)
                    if (duplicate) drawBadge(54f)
                    if (dx==0) store.snapshot(script,"icon.png",bmp.cropPng(icon))
                }
            }
            return bmp.cropPng(Region(0,0,game.width,game.height))
        } finally { bmp.recycle() }
    }

    private val destination by lazy { frame(title="INBOX",middle="REWARDS",button="") }

    private inner class Screen(private val first:ByteArray,private val last:ByteArray):com.konpaku.autoapp.device.SimulatedFrameDevice() {
        var down=0
        var up=0
        var loggedBeforeDown=false
        override fun valid(pkg:String)=pkg==game.pkg
        override fun start(pkg:String,width:Int,height:Int,dpi:Int):Int=error("Unexpected launch")
        override fun stop()=Unit
        override fun destroy()=Unit
        override fun preview(surface:Surface?)=Unit
        override fun localFrame(pkg: String) = frame()
        override fun frame()=if (up==0) first else last
        override fun touch(action:Int,x:Int,y:Int,contact:Int):Boolean {
            if (action==3) return true
            check(x==278 && y==250 && contact==0) { "Unexpected tap ($x,$y)" }
            when (action) {
                0 -> {
                    loggedBeforeDown=store.runPath(script).entries.any { it.type=="SHIFT" }
                    down++
                }
                1 -> up++
                else -> error("Unexpected event")
            }
            return true
        }
    }

    private fun setup(artwork:Boolean=false) {
        store.snapshot(script,step.before,frame(artwork=artwork))
        store.snapshot(script,step.after,destination)
        store.save(script)
    }

    @Test fun textMovesWithoutChangingTheSavedScriptAndProofPrecedesTheTap() = runBlocking {
        setup()
        val device=Screen(frame(48),destination)
        val player=Player(device,app.vision,store,onPause={ error("Unexpected pause $it") })
        player.autoOffset=true
        assertEquals("已完成 1 轮",withTimeout(32_000) { player.play(script) })
        assertTrue(device.loggedBeforeDown)
        assertEquals(1,device.down)
        assertEquals(1,device.up)
        assertEquals(2,store.runPath(script).entries.count { it.type=="SHIFT" })
        assertEquals(script,store.scripts().single())
    }

    @Test fun anchoredIconAndDuplicateArtworkAreDistinguished() = runBlocking {
        setup(artwork=true)
        val target=step.copy(kind=Kind.TAP_IMAGE,x=100,text="",image="icon.png",
            templateBox=icon,region=Region(70,216,130,284),
            imageGroup=ImageGroup(icon,anchor=WordAnchor("TASKS",130,0)))
        val trial=NavigationOffset(script.copy(steps=listOf(target)),target,store,app.vision)
        val live=frame(48,artwork=true)
        trial.probe(live)
        val hit=trial.confirm(capture={ BitmapFactory.decodeByteArray(live,0,live.size)!! },record={})
        assertEquals(Hit(148,250),hit)
        assertTrue(runCatching { trial.probe(frame(48,artwork=true,duplicate=true)) }.isFailure)
    }

    @Test fun cannotUseAMissingNegativeAnotherPageOrAnUnstableCapture() = runBlocking {
        setup()
        val trial=NavigationOffset(script,step,store,app.vision)
        val good=frame(48)
        val wrong=frame(48,title="PROFILE")
        trial.probe(good)
        fun reached(bytes:ByteArray):Boolean {
            val image=BitmapFactory.decodeByteArray(bytes,0,bytes.size)!!
            return try { trial.arrived(image,FrameMatcher(script,store,app.vision).read(image)) }
                finally { image.recycle() }
        }
        assertTrue(reached(destination))
        assertFalse(reached(frame(title="INBOX")))
        assertFalse(reached(frame(title="PROFILE",middle="INBOX",button="")))
        var observations=0
        var logged=false
        val unstable=runCatching { trial.confirm(capture={
            val screen=if (++observations==2) wrong else good
            BitmapFactory.decodeByteArray(screen,0,screen.size)!!
        },record={ logged=true }) }
        assertTrue(unstable.isFailure)
        assertFalse(logged)
        assertTrue(runCatching { trial.probe(frame(48,title="TASKS")) }.isFailure)
        assertTrue(runCatching { trial.probe(frame(48,middle="Confirm")) }.isFailure)
        assertTrue(runCatching { trial.probe(frame(48,title="INBOX")) }.isFailure)
        assertTrue(runCatching { trial.probe(frame(120)) }.isFailure)
        store.snapshot(script,step.after,frame(title="INBOX"))
        assertTrue(runCatching { trial.probe(good) }.isFailure)
    }

    @Test fun disabledByDefaultAndAnUnconfirmedTapIsNeverRepeatedAfterResume() = runBlocking {
        setup()
        val live=frame(48)
        for (enabled in listOf(false,true)) {
            val device=Screen(live,live)
            val pauses=mutableListOf<String>()
            lateinit var player:Player
            player=Player(device,app.vision,store,onPause={
                pauses+=it
                if (enabled && pauses.size==1) player.resume() else player.stop()
            })
            player.autoOffset=enabled
            withTimeout(34_000) { player.play(script) }
            assertEquals(if (enabled) 1 else 0,device.down)
            assertEquals(if (enabled) 2 else 1,pauses.size)
            if (enabled) assertTrue(pauses.all { "不会重发" in it })
        }
    }
}
