package com.konpaku.autoapp.engine

import android.graphics.*
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.data.Region
import com.konpaku.autoapp.vision.Label
import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

class InteractiveMatchTest {
    private val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AutoApp
    private val game=Game("demo.local","Demo",480,300)
    private val step=Step("word",Kind.TAP_TEXT,x=100,y=86,text="代行")
    private val script=Script(game,"Test",listOf(step))
    @Test fun partialWordsAndStrictOutcomes() {
        val matcher=FrameMatcher(script,app.store,app.vision)
        val frame=Bitmap.createBitmap(480,300,Bitmap.Config.ARGB_8888)
        try {
            val label=Label("代 行 ４０",Rect(80,60,142,110),.98f)
            assertNotNull(matcher.find(step,frame,listOf(label)))
            assertNull(matcher.find(step.copy(fuzzy=false),frame,listOf(label)))
            assertFalse(matcher.arrived(Outcome(text="代行"),frame,listOf(label)))
            assertTrue(matcher.arrived(Outcome(text="代行40"),frame,listOf(label)))
            val another=label.copy(box=Rect(120,170,255,208))
            assertEquals(111,matcher.find(step,frame,listOf(label,another))?.x)
            assertTrue(runCatching { matcher.find(step.copy(x=8),frame,listOf(label,another)) }.isFailure)
        } finally {frame.recycle()}
    }
    @Test fun unsavedTemplateLocatesClickOutsideTemplateWithoutTouchingScreen() {
        val page=Bitmap.createBitmap(480,300,Bitmap.Config.ARGB_8888)
        val tile=Bitmap.createBitmap(48,30,Bitmap.Config.ARGB_8888)
        try {
            tile.eraseColor(Color.BLUE)
            Canvas(tile).drawCircle(14f,13f,8f,Paint().apply{color=Color.YELLOW})
            page.eraseColor(Color.BLACK)
            Canvas(page).drawBitmap(tile,60f,75f,null)
            val bytes=ByteArrayOutputStream().also {tile.compress(Bitmap.CompressFormat.PNG,100,it)}.toByteArray()
            val m=FrameMatcher(script,app.store,app.vision,drafts=mapOf("test.png" to bytes))
            val action=step.copy(kind=Kind.TAP_IMAGE,image="test.png",text="",x=105,y=50,templateBox=Region(30,35,78,65))
            val hit=m.find(action,page,emptyList())!!
            assertEquals(135,hit.x)
            assertEquals(90,hit.y)
            assertTrue(m.evidence!!.score>.98f)
            assertTrue(runCatching { m.find(action.copy(x=470),page,emptyList()) }.isFailure)
        } finally {page.recycle();tile.recycle()}
    }
}
