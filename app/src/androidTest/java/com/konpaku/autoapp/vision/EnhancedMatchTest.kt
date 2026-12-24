package com.konpaku.autoapp.vision

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.data.Binarize
import com.konpaku.autoapp.data.Enhancement
import com.konpaku.autoapp.data.MaskGrid
import org.junit.Assert.*
import org.junit.Test

class EnhancedMatchTest {
    @Test fun maskSkipsChangingBadgeAndRejectsAmbiguityAndDisabledButton() {
        val frame = Bitmap.createBitmap(320,128,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(frame)
        canvas.drawColor(Color.BLACK)
        fun button(x:Int,badge:Int,base:Int) {
            val paint = Paint().apply { color = base }
            canvas.drawRect(x.toFloat(),32f,x+96f,96f,paint)
            paint.color = Color.WHITE
            canvas.drawCircle(x+26f,64f,17f,paint)
            paint.color = badge
            canvas.drawRect(x+69f,44f,x+88f,78f,paint)
        }
        button(32, Color.WHITE, Color.BLUE)
        val ref = Bitmap.createBitmap(frame,32,32,96,64)
        val config = Enhancement(gray=true,mask=MaskGrid.empty.rectangle(.65f,0f,1f,1f).encode())
        try {
            Vision(InstrumentationRegistry.getInstrumentation().targetContext).use { vision ->
                button(32,Color.RED,Color.BLUE)
                val hit = requireNotNull(vision.matchEnhanced(frame,ref,null,config))
                assertEquals(Rect(32,32,128,96),hit.box)
                assertTrue(hit.score > .97f)
                button(180,Color.RED,Color.BLUE)
                assertNull(vision.matchEnhanced(frame,ref,null,config))
                val map = vision.templateHeatmap(frame,ref,Rect(16,8,301,120),config)
                assertEquals(setOf(16,164),map.peaks.take(2).map { it.x }.toSet())
                assertTrue(map.peaks.take(2).all { it.y == 24 && it.score > .97f })
                assertTrue(requireNotNull(map.gap) < .01f)
                assertFalse(frame.isRecycled || ref.isRecycled)
                val left = Rect(16,0,144,128)
                assertNotNull(vision.matchEnhanced(frame,ref,left,config))
                button(32,Color.GRAY,Color.DKGRAY)
                assertNull(vision.matchEnhanced(frame,ref,left,config))
            }
        } finally { frame.recycle(); ref.recycle() }
    }

    @Test fun localOcrKeepsScreenCoordinatesAndOriginalPixels() {
        val frame = Bitmap.createBitmap(480,240,Bitmap.Config.ARGB_8888)
        frame.eraseColor(Color.BLACK)
        Canvas(frame).drawText("REWARDS",145f,160f,Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color=Color.WHITE
            textSize=36f
        })
        val bounds = Rect(120,104,360,184)
        try {
            Vision(InstrumentationRegistry.getInstrumentation().targetContext).use { vision ->
                val labels = vision.readEnhanced(frame,bounds,Enhancement(scale=2,gray=true))
                assertTrue(labels.any { bounds.contains(it.box) && it.box.centerX()>180 })
                for (binary in Binarize.entries) {
                    val settings = Enhancement(binary=binary,stroke=1,denoise=true,sharpen=true,
                        contrast=120,clahe=true,invert=true)
                    val enhanced = vision.enhancedPreview(frame,settings)
                    assertEquals(frame.width,enhanced.width)
                    enhanced.recycle()
                }
                assertEquals(Color.BLACK,frame.getPixel(1,1))
            }
        } finally { frame.recycle() }
    }
}
