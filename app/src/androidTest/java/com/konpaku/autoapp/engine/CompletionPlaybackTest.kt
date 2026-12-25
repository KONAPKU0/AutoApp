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
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Real OCR with a generated row. The visible button stays put even when the row is replaced. */
class CompletionPlaybackTest {
    private val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AutoApp
    private val root=File(app.cacheDir,"completion-${UUID.randomUUID()}")
    private val store=Store(root)
    private val game=Game("example.completion","Demo",680,340)
    private val step=Step("任务奖励",Kind.TAP_TEXT,510,215,text="CLAIM",before="before.png",
        timeoutMs=5_000,outcome=Outcome("CLAIMED"))
    private val source=Script(game,"test",listOf(step))

    private fun page(status:String, row:String="TRAINING"):ByteArray {
        val image=Bitmap.createBitmap(game.width,game.height,Bitmap.Config.ARGB_8888)
        return try {
            val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize=48f
                color=Color.WHITE
                textAlign=Paint.Align.CENTER
            }
            Canvas(image).apply {
                drawColor(Color.rgb(24,34,46))
                drawText("DAILY",340f,75f,paint)
                drawText(row,160f,232f,paint)
                drawText(status,510f,232f,paint)
            }
            image.cropPng(Region(0,0,game.width,game.height))
        } finally { image.recycle() }
    }

    private val pending=page("CLAIM")
    private val done=page("CLAIMED")
    private val other=page("CLAIM","MISSIONS")
    private val script by lazy {
        store.snapshot(source,step.before,pending)
        fun row(label:String)=listOf(StatusWord("DAILY",340,58),StatusWord("TRAINING",160,215),StatusWord(label,510,215))
        source.withCompletion(0,1,step.suggestCompletion(row("CLAIM"),row("CLAIMED"))).also { store.save(it) }
    }

    private inner class Screen(private val read:(Int)->ByteArray):com.konpaku.autoapp.device.SimulatedFrameDevice() {
        var frames=0
        var taps=0
        var up=false
        override fun start(pkg:String,width:Int,height:Int,dpi:Int):Int=error("Unexpected launch")
        override fun stop()=Unit
        override fun destroy()=Unit
        override fun preview(surface:Surface?)=Unit
        override fun valid(pkg:String)=pkg==game.pkg
        override fun localFrame(pkg: String) = frame()
        override fun frame():ByteArray {
            frames++
            return if (up) done else read(frames)
        }
        override fun touch(action:Int,x:Int,y:Int,contact:Int):Boolean {
            if (action==0) taps++
            if (action==1) up=true
            return true
        }
    }

    @After fun cleanup() { root.deleteRecursively() }

    @Test fun activeTaskRequiresTwoChecksAndFreshRowEvidenceBeforeDispatch() = runBlocking {
        val screen=Screen { pending }
        val player=Player(screen,app.vision,store,onPause={ error("Unexpected pause $it") })
        assertEquals("已完成 1 轮",withTimeout(30_000) { player.play(script) })
        assertEquals(1,screen.taps)
        assertTrue(screen.frames>=6)
        assertTrue(player.endpointVerified)
    }

    @Test fun interleavedEvidenceCannotCountAsTwoConfirmedSkips() = runBlocking {
        val screen=Screen { if (it==2) other else done }
        val player=Player(screen,app.vision,store,onPause={ error("Unexpected pause $it") })
        assertEquals("已完成 1 轮",withTimeout(30_000) { player.play(script) })
        assertTrue(screen.frames>=4)
        assertEquals(0,screen.taps)
        assertTrue(player.endpointVerified)
    }

    @Test fun firstLookupAndFinalCaptureCannotUseEvidenceFromThePreviousRow() = runBlocking {
        for (swap in listOf(3,4,5,6)) {
            val screen=Screen { if (it>=swap) other else pending }
            lateinit var player:Player
            val issues=mutableListOf<String>()
            player=Player(screen,app.vision,store,onPause={ issues+=it; player.stop() })
            withTimeout(30_000) { player.play(script) }
            assertTrue(issues.single().contains("未点击"))
            assertTrue(screen.frames>=swap)
            assertEquals(0,screen.taps)
        }
    }

    @Test fun aLateChangeCannotTurnAStaleDoneBannerIntoASuccessfulSkip() = runBlocking {
        val screen=Screen { if (it<=2) done else pending }
        lateinit var player:Player
        val issues=mutableListOf<String>()
        player=Player(screen,app.vision,store,onPause={ issues+=it; player.stop() })
        withTimeout(30_000) { player.play(script) }
        assertTrue(issues.single().contains("未点击或跳过"))
        assertFalse(player.endpointVerified)
        assertEquals(0,screen.taps)
    }
}
