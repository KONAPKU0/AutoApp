package com.konpaku.autoapp.vision

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class IconEmbeddingDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val roi = Rect(387,221,451,285)

    @Test fun dynamicBackgroundAndDisabledAppearanceStaySeparate() {
        val model = requireNotNull(IconEmbedding.load(context))
        val screen = Bitmap.createBitmap(1280,720,Bitmap.Config.ARGB_8888)
        fun sprite(variant: Int, dx: Int, alternate: Boolean, disabled: Boolean): FloatArray {
            val colors = intArrayOf(0x18344c,0x8d2d6f,0x48502a,0x9d562c,0x215872,0x0c2331)
            val pixels = IntArray(64*64) { i ->
                val x = i%64 - 32 - dx
                val y = i/64 - 32
                val ink = if (alternate) x*x+y*y in 91..224
                    else minOf(abs(x),abs(y)) < 4 && maxOf(abs(x),abs(y)) <= 15
                val rgb = when {
                    ink -> if (disabled) 0x7a7a7a else 0xf5bb2b
                    x*x+y*y <= 24*24 -> if (disabled) 0x2b2b2b else 0x264ea5
                    (3*(i%64)+i/64+variant*17)%35 < 10 -> colors[2*variant+1]
                    else -> colors[2*variant]
                }
                rgb or 0xff000000.toInt()
            }
            screen.setPixels(pixels,0,64,roi.left,roi.top,64,64)
            return requireNotNull(model.encode(screen,roi))
        }
        try {
            assertNull(model.encode(screen,roi))
            assertNull(model.encode(screen,Rect(-1,0,50,50)))
            val positive = listOf(sprite(0,0,false,false))
            val negatives = listOf(sprite(0,0,true,false),sprite(0,0,false,true))
            var vetoes = 0
            for (dx in listOf(1,-1)) for (i in 0..2) {
                val query = sprite(if(dx>0) 1 else 2,dx,i==1,i==2)
                val evidence = requireNotNull(IconEmbedding.compare(query,positive,negatives))
                if (evidence.reject) vetoes++
                assertEquals(i != 0,evidence.reject)
                assertFalse(evidence.ambiguous)
            }
            // Includes getPixels and comparison, excludes model load and OCR.
            repeat(30) { model.encode(screen,roi) }
            val times = LongArray(100) {
                val start = SystemClock.elapsedRealtimeNanos()
                check(IconEmbedding.compare(requireNotNull(model.encode(screen,roi)),positive,negatives)!!.reject)
                SystemClock.elapsedRealtimeNanos()-start
            }.sorted()
            Log.i("IconEmbedding","64x64 samples=100 p50Us=${times[49]/1000} p95Us=${times[94]/1000} vetoes=$vetoes/4")
        } finally { screen.recycle() }
    }
}
