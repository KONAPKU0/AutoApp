package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.ui.RecognitionRule
import com.konpaku.autoapp.ui.SampleSource
import com.konpaku.autoapp.ui.withReference
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Synthetic scenes, private cache and local matcher only. Never attach to a device session. */
class EvidenceRepairDeviceTest {
    private val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AutoApp
    private val root=File(app.cacheDir,"evidence-${UUID.randomUUID()}")
    private val store=Store(root).apply { replayEvidence.enabled=true }
    private val game=Game("example.evidence","Demo",480,288)
    private val box=Region(80,100,128,142)
    private val area=Region(54,76,161,193)
    private val resultArea=Region(250,100,360,201)
    private val action=Step("Icon",Kind.TAP_IMAGE,104,121,image="day.png",before="before.png",after="old.png",
        templateBox=box,region=area,threshold=.95f,outcome=Outcome(image="finish.png",region=resultArea,threshold=.95f))
    private val script=Script(game,"Repair",listOf(action))
    private val position=StepAddress(0)
    private val images=mutableListOf<Bitmap>()
    @After fun cleanup() {
        images.forEach { it.recycle() }
        root.deleteRecursively()
    }
    private fun Bitmap.png()=ByteArrayOutputStream().use {
        check(compress(Bitmap.CompressFormat.PNG,100,it))
        it.toByteArray()
    }
    private fun picture(width:Int,height:Int)=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
        .also { images.add(it) }
    private fun scene(seed:Int, name:String, result:Boolean=false):Bitmap {
        val patch=picture(48,42)
        val random=Random(seed)
        for (x in 0 until 48) for (y in 0 until 42)
            patch.setPixel(x,y,Color.rgb(random.nextInt(256),random.nextInt(256),random.nextInt(256)))
        store.snapshot(script,name,patch.png())
        val frame=picture(game.width,game.height)
        Canvas(frame).drawBitmap(patch,if(result) 282f else 80f,if(result) 131f else 100f,null)
        return frame
    }

    @Test fun originalResultNewResultAndOtherAppearanceAreCheckedIndependently() = runBlocking {
        val day=scene(1,"day.png")
        val night=scene(2,"night.png")
        val wrong=scene(3,"wrong.png")
        val result=scene(4,"finish.png",true)
        val other=scene(5,"new.png",true)
        store.snapshot(script,"old.png",wrong.png())
        store.snapshot(script,"before.png",day.png())
        store.save(script)
        val marker=requireNotNull(action.outcome)
        store.replayEvidence.save(script,position,marker,day.png(),result.png())
        val pair=requireNotNull(store.replayEvidence.history(script,position,marker))
        val real=SampleSource("实跑结果",bytes=requireNotNull(pair.result)).load(app,script).also { images.add(it) }
        val matcher=FrameMatcher(script,store,app.vision,scripted=true)
        fun arrived(step:Step,frame:Bitmap)=matcher.arrived(requireNotNull(step.outcome),frame,emptyList())
        fun found(step:Step,frame:Bitmap)=matcher.find(step,frame,emptyList())?.positive==true
        assertFalse(arrived(action,wrong))
        assertTrue(arrived(action,real))
        store.snapshot(script,"frame-new.png",real.png())
        val newReference=action.withReference("frame-new.png")
        assertEquals(marker,newReference.outcome)
        assertTrue(arrived(newReference,real))
        assertFalse(arrived(newReference,day))
        val newRule=RecognitionRule.result(marker).copy(image="new.png")
        val updated=newReference.copy(outcome=newRule.applyResult(marker))
        assertTrue(arrived(updated,other))
        assertFalse(arrived(updated,real))
        assertFalse(arrived(updated,wrong))
        assertFalse(found(updated,night))
        val extra=RecognitionRule.target(updated).withGroup(listOf("night.png"),null,listOf("wrong.png"))
        val revised=extra.applyTarget(updated)
        assertTrue(found(revised,day))
        assertTrue(found(revised,night))
        assertFalse(found(revised,wrong))
        assertFalse(found(revised,other))
        val change=position.replace(script,revised)
        store.save(change)
        assertNull(store.replayEvidence.read(change,position,revised.outcome))
        assertNotNull(store.replayEvidence.history(change,position,revised.outcome))
        val undo=EditStack().apply { record(script,change) }
        store.save(requireNotNull(undo.undo(change)))
        val restored=store.scripts().single()
        assertEquals(script,restored)
        assertNotNull(store.replayEvidence.read(restored,position,marker))
        assertTrue(found(restored.steps.single(),day))
        assertFalse(found(restored.steps.single(),night))
        assertTrue(arrived(restored.steps.single(),result))
    }
}
