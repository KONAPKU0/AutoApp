package com.konpaku.autoapp.recorder

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.data.Game
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step
import com.konpaku.autoapp.data.Store
import com.konpaku.autoapp.engine.FrameMatcher
import com.konpaku.autoapp.ui.toDraft
import com.konpaku.autoapp.vision.Vision
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class DeltaDeviceTest {
    private fun sample(grey: Boolean, full: Boolean): Bitmap {
        val frame = Bitmap.createBitmap(512,320,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(frame)
        canvas.drawColor(Color.rgb(16,16,16))
        val pen = Paint()
        pen.color = if (grey) Color.GRAY else Color.rgb(245,160,0)
        canvas.drawRect(384f,152f,416f,184f,pen)
        if (full) {
            pen.color = Color.CYAN
            canvas.drawRect(208f,160f,336f,176f,pen)
        }
        return frame
    }

    @Test fun chosenPairMatchesBothChangesButNotEitherInIsolation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir,"delta-" + UUID.randomUUID())
        val store = Store(root)
        val vision = Vision(context)
        val step = Step("点击",x=400,y=164,before="before-0.jpg",after="after-0-1400.jpg",frames=listOf("frame-0-1100.jpg"))
        val script = Script(Game("test.local","示例",512,320),"按钮与进度",listOf(step))
        val before = sample(false,false)
        val partial = sample(true,false)
        val after = sample(true,true)
        try {
            fun save(file: String, frame: Bitmap) {
                val bytes = ByteArrayOutputStream().also { frame.compress(Bitmap.CompressFormat.PNG,100,it) }
                store.snapshot(script,file,bytes.toByteArray())
            }
            save(step.before,before)
            save(step.after,after)
            save(step.frames.single(),after)
            val reader = OutcomeExtractor(script,store,vision)
            assertTrue(reader.changes(0,after,after).changes.isEmpty())
            assertTrue(reader.changes(0,after,before).changes.isEmpty())
            val choices = reader.changes(0).changes
            assertEquals(2,choices.size)
            val drafts = choices.map { it.toDraft() }
            val pair = requireNotNull(drafts[0].build()).copy(all=true,more=listOf(requireNotNull(drafts[1].build())))
            val matcher = FrameMatcher(script,store,vision,drafts=drafts.flatMap { it.rule.draftImages.toList() }.toMap(),scripted=true)
            assertFalse(matcher.arrived(pair,before,emptyList(),beforeTap=true))
            assertFalse(matcher.arrived(pair,partial,emptyList()))
            assertTrue(matcher.arrived(pair,after,emptyList()))
        } finally {
            listOf(before,partial,after).forEach { it.recycle() }
            vision.close()
            root.deleteRecursively()
        }
    }
}
