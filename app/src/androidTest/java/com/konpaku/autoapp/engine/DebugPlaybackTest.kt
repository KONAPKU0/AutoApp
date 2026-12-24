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
import com.konpaku.autoapp.data.Outcome
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step
import com.konpaku.autoapp.data.Store
import com.konpaku.autoapp.device.IGameDevice
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Device tests use generated frames and an in-memory input recorder. */
class DebugPlaybackTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AutoApp
    private val root = File(app.cacheDir,"debug-${UUID.randomUUID()}")
    private val store = Store(root)
    private val game = Game("example.debug","调试",520,320)
    private fun scene(title: String) = Bitmap.createBitmap(game.width,game.height,Bitmap.Config.ARGB_8888).let { image ->
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            textSize = 48f
        }
        Canvas(image).apply {
            drawColor(Color.rgb(24,34,46))
            drawText(title,260f,68f,paint)
            drawText("任务",260f,183f,paint)
        }
        ByteArrayOutputStream().use {
            check(image.compress(Bitmap.CompressFormat.PNG,100,it))
            image.recycle()
            it.toByteArray()
        }
    }
    private val device = object: IGameDevice.Stub() {
        var down = 0
        var onDown: ()->Unit = {}
        var onUp: ()->Unit = {}
        @Volatile var snapshot = scene("HOME")
        override fun start(pkg:String,width:Int,height:Int,dpi:Int):Int = error("不应启动真实应用")
        override fun stop() = Unit
        override fun destroy() = Unit
        override fun preview(surface: Surface?) = Unit
        override fun valid(pkg:String) = pkg==game.pkg
        override fun localFrame(pkg: String) = frame()
        override fun frame() = snapshot
        override fun touch(action:Int,x:Int,y:Int,contact:Int):Boolean {
            if (action==0) {
                down++
                onDown()
            }
            if (action==1) onUp()
            return true
        }
    }
    private val pauses = Channel<String>(Channel.UNLIMITED)
    private val player = Player(device,app.vision,store,onPause={ pauses.trySend(it) },
        onResult={ _,_,_,_,_,_ -> error("调试不应登记为完成") })
    private val stop = Step("停止",Kind.STOP)
    private val tap = Step("任务",Kind.TAP_TEXT,text="任务",x=260,y=162,verifyResult=false)
    private val wait = Step("主页",Kind.WAIT_TEXT,text="HOME",timeoutMs=4_000)

    @After fun cleanup() { root.deleteRecursively() }

    @Test fun skipAndStepIntoNestedStopNeverSendInput() = runBlocking {
        withTimeout(10_000) {
            val loop = Step("循环",Kind.LOOP,yes=listOf(stop))
            val script = Script(game,"调试",listOf(tap,loop,tap))
            val job = async { player.playDebug(script,emptySet()) }
            pauses.receive()
            val first = requireNotNull(player.debugPoint)
            assertEquals(0,first.index)
            assertTrue(runCatching { player.play(script,trial=0) }.exceptionOrNull() is IllegalStateException)
            player.debugSkip(first)
            player.resume()
            pauses.receive()
            val second = requireNotNull(player.debugPoint)
            assertEquals(1,second.index)
            player.debugSingle(second)
            player.resume()
            pauses.receive()
            val nested = requireNotNull(player.debugPoint)
            assertTrue(nested.nested)
            assertFalse(nested.canSkip)
            assertFalse(nested.canEdit)
            player.resume()
            assertEquals("脚本已结束",job.await())
            assertEquals(0,device.down)
            assertFalse(player.debugging)
            assertNull(player.debugPoint)
        }
    }

    @Test fun failedObservationCanBeRepairedAndReevaluatedBeforeContinuing() = runBlocking {
        withTimeout(30_000) {
            val initial = wait.copy(text="MISSING")
            val script = Script(game,"调试",listOf(initial,stop))
            val job = async { player.playDebug(script,setOf(1)) }
            assertTrue(pauses.receive().contains("等待目标超时"))
            val failed = requireNotNull(player.debugPoint)
            assertTrue(failed.canEdit)
            val updated = player.validateDebugEdit(failed,wait)
            store.save(updated)
            player.replaceDebugTarget(failed,updated)
            player.resume()
            pauses.receive()
            val next = requireNotNull(player.debugPoint)
            assertEquals(1,next.index)
            assertEquals(updated,next.script)
            assertEquals(updated,store.scripts().single())
            player.stop()
            assertEquals("已停止",job.await())
            assertEquals(0,device.down)
        }
    }

    @Test fun pauseDuringDownCannotRepeatEvenWithoutOutcome() = runBlocking {
        withTimeout(20_000) {
            device.onDown = { player.pause() }
            val script = Script(game,"调试",listOf(tap))
            val job = async { player.playDebug(script,emptySet()) }
            pauses.receive()
            player.resume()
            while (player.debugPoint?.dispatched != true) delay(20)
            val sent = requireNotNull(player.debugPoint)
            assertFalse(sent.canEdit)
            assertFalse(sent.canSkip)
            player.resume()
            assertTrue(job.await().contains("避免重复"))
            assertEquals(1,device.down)
        }
    }

    @Test fun sentTapOnlyRechecksOutcomeAfterResume() = runBlocking {
        withTimeout(25_000) {
            device.onUp = { player.pause() }
            val action = tap.copy(verifyResult=true,outcome=Outcome(text="REWARDS"))
            val job = async { player.playDebug(Script(game,"调试",listOf(action)),emptySet()) }
            pauses.receive()
            player.resume()
            while (player.debugPoint?.dispatched != true) delay(20)
            val sent = requireNotNull(player.debugPoint)
            assertFalse(sent.canEdit)
            assertFalse(sent.canSkip)
            device.snapshot = scene("REWARDS")
            player.resume()
            assertEquals("调试结束",job.await())
            assertEquals(1,device.down)
        }
    }
}
