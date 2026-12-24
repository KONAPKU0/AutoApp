package com.konpaku.autoapp.vision

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class MobileFeaturesDeviceTest {
    @Test fun pooledBackboneRanksSameGlyphAheadOfDifferentOne() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val model=MobileFeatures(context.assets)
        val image=Bitmap.createBitmap(88,80,Bitmap.Config.ARGB_8888)
        val normal=FloatArray(96).also { it[0]=1f }
        try {
            fun draw(cross:Boolean,dx:Float):SearchVector {
                val canvas=Canvas(image)
                canvas.drawColor(Color.DKGRAY)
                val p=Paint().apply { color=Color.YELLOW }
                if (cross) {
                    canvas.drawRect(19f+dx,35f,69f+dx,45f,p)
                    canvas.drawRect(39f+dx,15f,49f+dx,65f,p)
                } else {
                    p.style=Paint.Style.STROKE
                    p.strokeWidth=7f
                    canvas.drawCircle(44f,40f,26f,p)
                }
                val desc=requireNotNull(model.encode(image))
                assertEquals(576,desc.size)
                return SearchVector(normal,desc)
            }
            val a=draw(true,0f)
            assertEquals(1f,a.similarity(a)!!,.0001f)
            assertTrue(a.similarity(draw(true,1f))!!>a.similarity(draw(false,0f))!!)
            assertEquals(1f,a.similarity(SearchVector(normal,null))!!,.0001f)
            model.close()
            assertNull(model.encode(image))
        } finally { model.close();image.recycle() }
    }
}
