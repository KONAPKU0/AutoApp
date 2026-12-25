package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.vision.Label
import java.io.ByteArrayOutputStream
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Synthetic frames only. Check the same matcher as playback, including the final result polarity. */
class DisappearanceDeviceTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AutoApp
    private val frame = Bitmap.createBitmap(320,140,Bitmap.Config.ARGB_8888)
    private val box = Region(20,30,84,94)
    private val step = Step("Icon",Kind.TAP_IMAGE,42,61,image="tile.png",templateBox=box,threshold=.90f)
    private val script = Script(Game("demo.icons","Demo",320,140),"test",listOf(step))
    private val matcher by lazy {
        render(1)
        val tile = Bitmap.createBitmap(frame,20,30,64,64)
        val png = try {
            ByteArrayOutputStream().use { out ->
                check(tile.compress(Bitmap.CompressFormat.PNG,100,out))
                out.toByteArray()
            }
        } finally { tile.recycle() }
        FrameMatcher(script,app.store,app.vision,drafts=mapOf("tile.png" to png),scripted=true)
    }
    private val settings = listOf(Enhancement(), Enhancement(gray=true),
        Enhancement(weighted=true,mask=MaskGrid.empty.rectangle(.8f,0f,1f,1f).encode()))

    @After fun release() = frame.recycle()

    private fun render(copies: Int, grey: Boolean = false) {
        val canvas = Canvas(frame)
        canvas.drawColor(Color.BLACK)
        val pen = Paint().apply { color = if (grey) Color.rgb(205,205,205) else Color.rgb(240,220,155) }
        repeat(copies) { i ->
            val left=20f+160*i
            canvas.drawRect(left+5,36f,left+36,90f,pen)
            canvas.drawRect(left+36,46f,left+59,59f,pen)
        }
    }

    @Test fun twoStrongMatchesNeverProveDisappearanceOrAuthorizeTap() {
        val m = matcher
        val words = listOf(Label("DAY",Rect(102,32,142,92),.99f))
        for (p in settings) {
            val gone = Outcome(image=step.image,enhance=p,sense=ResultSense.DISAPPEARS,threshold=step.threshold)
            val tap = step.copy(enhance=p,outcome=gone)
            render(1)
            assertEquals(Hit(42,61),m.find(tap,frame,words))
            assertFalse(m.arrived(gone,frame,words,beforeTap=true))
            render(2)
            repeat(2) {
                assertNull(m.find(tap,frame,words))
                assertTrue(m.vetoed)
                assertFalse(m.arrived(gone,frame,words))
                assertFalse(m.arrived(gone.copy(sense=ResultSense.APPEARS),frame,words))
            }
            assertNull(m.find(tap.copy(otherwiseText="DAY"),frame,words))
            assertNull(m.find(tap.copy(kind=Kind.IF,otherwiseText="DAY"),frame,words))
            val combined = gone.copy(more=listOf(Outcome(text="DAY")),all=true)
            assertFalse(m.arrived(combined,frame,words))
            assertTrue(m.arrived(combined.copy(all=false),frame,words))
            assertEquals(Hit(42,61),m.find(tap.copy(region=Region(0,0,120,132)),frame,words))
            assertEquals(Hit(42,61),m.find(Step("Point",Kind.TAP,x=42,y=61),frame,words))
            render(0)
            assertTrue(m.arrived(gone,frame,words))
            assertTrue(m.arrived(combined,frame,words))
        }
    }

    @Test fun repeatedIconsNeedAnchorAndMissingAnchorCannotProveDisappearance() {
        val m = matcher
        val words = listOf(Label("DAY",Rect(102,32,142,92),.99f))
        render(2)
        val group = ImageGroup(box, anchor=WordAnchor("DAY",70,0))
        val gone = Outcome(image=step.image,imageGroup=group,sense=ResultSense.DISAPPEARS)
        assertEquals(Hit(42,61),m.find(step.copy(imageGroup=group),frame,words))
        assertFalse(m.arrived(gone,frame,emptyList()))
        assertFalse(m.arrived(gone.copy(imageGroup=ImageGroup(box)),frame,words))
        render(0)
        assertTrue(m.arrived(gone,frame,words))
    }

    @Test fun desaturatedStrongContoursAreNotAnEmptyPage() {
        val m = matcher
        render(1,grey=true)
        for (p in settings) {
            val gone = Outcome(image=step.image,enhance=p,sense=ResultSense.DISAPPEARS,threshold=.90f)
            assertNull(m.find(step.copy(enhance=p),frame,emptyList()))
            assertFalse(m.arrived(gone,frame,emptyList()))
        }
    }

    @Test fun textDisappearanceAlsoNeedsAnIdentifiableReference() {
        val m = matcher
        val words = listOf(Label("Accept",Rect(20,30,84,94),.99f),
            Label("Accept",Rect(180,30,244,94),.99f))
        val result = Outcome(text="Accept",sense=ResultSense.DISAPPEARS)
        assertTrue(m.arrived(result,frame,words,beforeTap=true))
        assertFalse(m.arrived(result,frame,words))
        assertFalse(m.arrived(result.copy(region=box),frame,words,beforeTap=true))
        assertTrue(m.arrived(result.copy(region=box),frame,words.drop(1)))
    }
}
