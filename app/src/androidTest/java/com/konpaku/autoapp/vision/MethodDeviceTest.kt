package com.konpaku.autoapp.vision

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Test

class MethodDeviceTest {
    private val vision = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AutoApp).vision
    private fun icon(other: Boolean = false): Bitmap {
        val image = Bitmap.createBitmap(160,160,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        canvas.drawColor(Color.rgb(10,32,82))
        val random = java.util.Random(31)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        repeat(145) {
            paint.color = Color.rgb(random.nextInt(256),random.nextInt(256),random.nextInt(256))
            canvas.drawCircle(random.nextInt(150)+5f,random.nextInt(150)+5f,random.nextInt(6)+2f,paint)
        }
        if (other) { paint.color = Color.RED; canvas.drawRect(10f,10f,130f,66f,paint) }
        return image
    }
    @Test fun descriptorAgreementScaleAndNegativeVeto() {
        val normal = icon()
        val wrong = icon(true)
        val frame = Bitmap.createBitmap(360,280,Bitmap.Config.ARGB_8888)
        val larger = Bitmap.createScaledBitmap(normal,176,176,true)
        val canvas = Canvas(frame)
        try {
            val box = Rect(80,60,240,220)
            canvas.drawBitmap(normal,80f,60f,null)
            for (method in listOf(PictureMethod.ORB,PictureMethod.AKAZE,PictureMethod.TEMPLATE)) {
                val hit = vision.matchEnhanced(frame,normal,null,Enhancement(method=method))
                assertEquals(method.name,box,hit?.box)
            }
            assertTrue(vision.acceptAppearance(frame,box,normal,listOf("no")) { wrong.copy(Bitmap.Config.ARGB_8888,false) })
            canvas.drawBitmap(wrong,80f,60f,null)
            assertFalse(vision.acceptAppearance(frame,box,normal,listOf("no")) { wrong.copy(Bitmap.Config.ARGB_8888,false) })
            canvas.drawBitmap(larger,72f,52f,null)
            val p = Enhancement(method=PictureMethod.TEMPLATE,fallback=PictureMethod.SCALE)
            val hit = vision.matchEnhanced(frame,normal,null,p,.94f)
            assertEquals(Rect(72,52,248,228),hit?.box)
        } finally { listOf(frame,larger,normal,wrong).forEach { it.recycle() } }
    }
    @Test fun trialChoosesOnlyVerifiedCandidates() {
        val normal = icon()
        val ref = Bitmap.createBitmap(320,260,Bitmap.Config.ARGB_8888)
        Canvas(ref).drawBitmap(normal,64f,40f,null)
        val live = ref.copy(Bitmap.Config.ARGB_8888,true)
        live.setPixel(5,2,Color.YELLOW)
        try {
            val result = requireNotNull(vision.compareMethods(ref,normal,Rect(64,40,224,200),
                Rect(0,0,320,260),listOf(live),Enhancement(),.92f,true))
            android.util.Log.i("PictureTrial",result.method)
            assertNotNull(result.settings.fallback)
            assertTrue(result.scores.all { it >= .92f })
        } finally { ref.recycle(); live.recycle(); normal.recycle() }
    }
}
