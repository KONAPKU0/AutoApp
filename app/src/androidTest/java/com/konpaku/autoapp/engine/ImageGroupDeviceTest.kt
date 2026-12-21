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
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class ImageGroupDeviceTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AutoApp
    private val group = ImageGroup(Region(48,48,112,112),listOf("night.png"))
    private val tap = Step("图标",Kind.TAP_IMAGE,90,72,image="day.png",templateBox=group.box,
        imageGroup=group,threshold=.93f)
    private val script = Script(Game("example.icons","Demo",360,160),"Demo",listOf(tap))
    private fun scene(day: Boolean, night: Boolean): Bitmap {
        val bitmap = Bitmap.createBitmap(360,160,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.DKGRAY)
        val ink = Paint()
        if (day) {
            ink.color = Color.YELLOW
            canvas.drawCircle(80f,80f,22f,ink)
        }
        if (night) {
            ink.color = Color.CYAN
            canvas.drawRect(210f,62f,250f,98f,ink)
            ink.color = Color.BLUE
            canvas.drawCircle(240f,73f,8f,ink)
        }
        return bitmap
    }

    private fun crop(frame: Bitmap, x: Int): ByteArray {
        val tile = Bitmap.createBitmap(frame,x-32,48,64,64)
        return try {
            ByteArrayOutputStream().use { out ->
                check(tile.compress(Bitmap.CompressFormat.PNG,100,out))
                out.toByteArray()
            }
        } finally { tile.recycle() }
    }

    @Test fun disputedMatchCannotPassThroughAlternateOrAuthorizeRetry() {
        val frame = scene(true,false)
        try {
            val sample = crop(frame,80)
            val matcher = FrameMatcher(script,app.store,app.vision,
                drafts=mapOf("day.png" to sample, "no.png" to sample, "another.png" to sample))
            val wait = tap.copy(kind=Kind.WAIT_IMAGE, imageGroup=ImageGroup(group.box,negative=listOf("no.png")),
                variants=listOf(ImageMarker("another.png",Region(0,0,160,160))))
            assertNull(matcher.find(wait,frame,emptyList()))
            assertTrue(matcher.vetoed)
            val goal = requireNotNull(tap.resultMarker(wait))
            assertFalse(matcher.arrived(goal,frame,emptyList()))
            assertTrue(matcher.arrived(goal,frame,emptyList(),beforeTap=true))
        } finally { frame.recycle() }
    }

    @Test fun uniqueAdditionalAppearanceMovesOffsetAndAnchorResolvesTwoLocations() {
        val both = scene(true,true)
        val night = scene(false,true)
        try {
            val matcher = FrameMatcher(script,app.store,app.vision,
                drafts=mapOf("day.png" to crop(both,80),"night.png" to crop(both,230)))
            assertEquals(Hit(240,72),matcher.find(tap,night,emptyList()))
            assertThrows(IllegalStateException::class.java) { matcher.find(tap,both,emptyList()) }
            val locked = tap.copy(imageGroup=group.copy(anchor=WordAnchor("Daily",65,0)))
            val texts = listOf(Label("Daily",Rect(272,64,318,96),.99f))
            assertNull(matcher.find(locked,both,emptyList()))
            assertEquals(Hit(240,72),matcher.find(locked,both,texts))
            val wait = locked.copy(kind=Kind.WAIT_IMAGE,variants=listOf(ImageMarker("night.png",Region(160,24,300,131))))
            assertNull(matcher.find(wait,night,emptyList()))
            val goal = requireNotNull(tap.resultMarker(wait))
            assertFalse(matcher.arrived(goal,night,emptyList()))
            assertTrue(matcher.arrived(goal,night,texts))
            assertThrows(IllegalStateException::class.java) {
                matcher.find(locked,both,texts+Label("Daily",Rect(122,64,168,96),.99f))
            }
        } finally { both.recycle(); night.recycle() }
    }
}
