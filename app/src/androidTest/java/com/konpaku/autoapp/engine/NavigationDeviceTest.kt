package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Color
import android.graphics.Rect
import android.view.Surface
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.device.IGameDevice
import com.konpaku.autoapp.vision.Label
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Real OCR and matching against generated pages. The device is a local stub. */
class NavigationDeviceTest {
    private val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AutoApp
    private val root=File(app.cacheDir,"routes-${UUID.randomUUID()}")
    private val store=Store(root)
    private val game=Game("example.route","Demo",520,320)
    private val step=Step("任务",Kind.TAP_TEXT,260,164,text="TASKS",before="start.png",after="end.png")
    private val source=Script(game,"入口",listOf(step))
    private val target=Step("检查目标",Kind.WAIT_TEXT,text="REWARDS",timeoutMs=1_200,before="expected.png")
    private val script=Script(game,"打开",listOf(target))
    private val title=Region(140,14,380,89)
    private val start=SavedPage("主页","page-start.png","HOME",title,WordAnchor("TASKS",0,115))
    private val end=SavedPage("目标页","page-end.png","INBOX",title,WordAnchor("REWARDS",0,115))
    @After fun cleanup() { root.deleteRecursively() }

    private fun frame(page:SavedPage):ByteArray {
        val image=Bitmap.createBitmap(game.width,game.height,Bitmap.Config.ARGB_8888)
        try {
            val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize=48f
                color=Color.WHITE
                textAlign=Paint.Align.CENTER
            }
            Canvas(image).apply {
                drawColor(Color.rgb(24,34,46))
                drawText(page.title,260f,68f,paint)
                drawText(page.word.text,260f,183f,paint)
            }
            store.snapshot(profileAssets(game),page.image,image.cropPng(title))
            return image.cropPng(Region(0,0,game.width,game.height))
        } finally { image.recycle() }
    }

    private class Screen(private val home:ByteArray,private val result:ByteArray):com.konpaku.autoapp.device.SimulatedFrameDevice() {
        var downs=0
        var ups=0
        var observations=0
        override fun valid(pkg:String)=pkg=="example.route"
        override fun start(pkg:String,width:Int,height:Int,dpi:Int):Int=error("Unexpected launch")
        override fun stop()=Unit
        override fun destroy()=Unit
        override fun preview(surface:Surface?)=Unit
        override fun localFrame(pkg: String) = frame()
        override fun frame():ByteArray {
            observations++
            return if (ups==0) home else result
        }
        override fun touch(action:Int,x:Int,y:Int,contact:Int):Boolean {
            if (action==3) return true
            check(x in 180..340 && y in 135..195 && contact==0)
            if (action==0) downs++ else if (action==1) ups++ else error("Unexpected action")
            check(downs<=1 && ups<=1)
            return true
        }
    }

    private fun setup():Screen {
        val first=frame(start)
        val second=frame(end)
        val cfg=GameAssist(pages=listOf(start,end))
        store.saveAssist(game,cfg)
        store.snapshot(source,step.before,first)
        store.snapshot(source,step.after,second)
        store.snapshot(script,target.before,second)
        store.save(source)
        store.save(script)
        val edge=NavigationVision(script,store,app.vision).propose(source,0)
        assertEquals(start.name,edge.from)
        assertEquals(end.name,edge.to)
        val permit=NavigationPermit(store.navRevision(script,cfg.pages),listOf(edge))
        store.approveNavigation(script,permit)
        return Screen(first,second)
    }

    @Test fun uniqueApprovedRouteReturnsToTheOriginalUnsentStepOnlyOnce() = runBlocking {
        val screen=setup()
        val player=Player(screen,app.vision,store,onPause={ error("Unexpected pause $it") })
        val result=withTimeout(30_000) { player.play(script) }
        assertEquals("已完成 1 轮",result)
        assertEquals(1,screen.downs)
        assertEquals(1,screen.ups)
        assertTrue(screen.observations>=8)
        assertEquals(1,store.runPath(script).entries.count { it.type=="ROUTE" })
    }

    @Test fun replacedNavigationProofStopsBeforeDispatch() = runBlocking {
        val screen=setup()
        store.file(source,step.after).appendBytes(byteArrayOf(0))
        val paused=mutableListOf<String>()
        lateinit var player:Player
        player=Player(screen,app.vision,store,onPause={paused+=it;player.stop()})
        withTimeout(20_000) { player.play(script) }
        assertTrue(paused.single().contains("找回中止"))
        assertEquals(0,screen.downs)
    }

    @Test fun unverifiedNavigationNeverDispatchesAgain() = runBlocking {
        setup()
        val denied=frame(start.copy(title="Confirm",image="page-confirm.png"))
        val screen=Screen(store.file(source,step.before).readBytes(),denied)
        lateinit var player:Player
        val pauses=mutableListOf<String>()
        player=Player(screen,app.vision,store,onPause={ pauses+=it;player.resume() })
        val stopped=withTimeout(24_000) { player.play(script) }
        assertTrue(stopped.contains("停止"))
        assertTrue(pauses.single().contains("未确认"))
        assertEquals(1,screen.downs)
    }

    @Test fun duplicateTargetsAndUncertainPageIdentityCannotChooseAControl() {
        val route=NavigationVision(script,store,app.vision)
        val button=Label("TASKS",Rect(180,140,340,190),.97f)
        val title=Label("HOME",Rect(180,24,340,84),.97f)
        val lines=listOf(button,title)
        assertEquals(260,route.button(step,lines).x)
        assertTrue(runCatching { route.button(step,lines+button) }.isFailure)
        assertTrue(runCatching { route.button(step,listOf(title,button.copy(score=.75f))) }.isFailure)
        val image=frame(start)
        val cfg=GameAssist(pages=listOf(start,start.copy(name="其他页")))
        val matcher=NavigationVision(script,store,app.vision,cfg)
        val bitmap=android.graphics.BitmapFactory.decodeByteArray(image,0,image.size)!!
        try {
            assertTrue(runCatching { matcher.page(bitmap,lines) }.isFailure)
            assertNull(matcher.page(bitmap,listOf(title)))
        } finally { bitmap.recycle() }
    }
}
