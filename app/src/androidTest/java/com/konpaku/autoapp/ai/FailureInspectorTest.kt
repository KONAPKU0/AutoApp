package com.konpaku.autoapp.ai

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Uses generated, local images and the production OCR and matcher. No network or device input. */
class FailureInspectorTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AutoApp
    private val folder = File(app.cacheDir, "report-" + UUID.randomUUID())
    private val store = Store(folder)
    private val inspector = FailureInspector(store, app.vision)
    private val step = Step("进入任务", Kind.TAP_IMAGE, before = "before.jpg", image = "target.png",
        region = Region(50, 140, 150, 260))
    private val script = Script(Game("test.local", "模拟游戏", 512, 320), "模拟日常", listOf(step))

    private fun page(column: Int): Bitmap {
        val image = Bitmap.createBitmap(512, 320, Bitmap.Config.ARGB_8888)
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 48f
            textAlign = Paint.Align.CENTER
        }
        Canvas(image).apply {
            drawColor(Color.rgb(24, 34, 46))
            drawText("HOME", 256f, 66f, pen)
            drawCircle(column.toFloat(), 200f, 22f, pen)
        }
        return image
    }

    private fun snapshot(file: String, image: Bitmap) {
        try {
            val bytes = ByteArrayOutputStream()
            check(image.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            store.snapshot(script, file, bytes.toByteArray())
        } finally { image.recycle() }
    }

    private fun incident(): TaskRecord {
        store.save(script)
        val stamp = store.file(script, "script.json").lastModified() + 1L
        val reference = page(100)
        snapshot(step.image, Bitmap.createBitmap(reference, 68, 168, 64, 64))
        snapshot(step.before, reference)
        val filename = "failure-$stamp.jpg"
        snapshot(filename, page(400))
        return TaskRecord("demo", "2026-12-13", script.game.pkg, script.game.name, "id", "测试",
            "part", script.id, script.name, 1, TaskState.FAILED, stamp, stamp,
            step = 1, reason = "等待目标超时", failureImage = filename)
    }

    @After fun cleanup() { folder.deleteRecursively() }

    @Test fun localMatcherFindsMovedIconButNeverProposesBlindClickOrLowerThreshold() {
        val input = incident()
        val item = inspector.inspect(script, input)
        assertNotNull(item.failure)
        assertNotNull(item.recorded)
        assertEquals(Finding.MOVED, item.diagnosis.target)
        assertEquals(Advice.REGION, item.diagnosis.local)
        assertNull(item.diagnosis.proposedTimeout())
        assertFalse(item.diagnosis.payload().toString().contains("image_url"))
    }

    @Test fun changedScriptAndSensitiveMessageCannotBeRepairedOrSent() {
        val original = incident()
        val old = inspector.inspect(script, original.copy(startedAt = 1L))
        assertTrue(old.stale)
        assertFalse(old.diagnosis.canSend)
        assertNull(old.diagnosis.proposedTimeout())
        val blocked = inspector.inspect(script, original.copy(reason = "登录或付费提示"))
        assertNull(blocked.failure)
        assertNull(blocked.recorded)
        assertFalse(blocked.diagnosis.canSend)
    }
}
