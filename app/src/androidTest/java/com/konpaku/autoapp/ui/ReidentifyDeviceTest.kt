package com.konpaku.autoapp.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Synthetic frame and in-memory templates only. No game, dispatch or cloud connection. */
class ReidentifyDeviceTest {
    private val host = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AutoApp
    private val game = Game("sample.review", "Demo", 512, 240)

    @Test fun comparesWrongManualTargetWithLocallyMatchedTextAndImageWithoutSaving() = runBlocking {
        val frame = Bitmap.createBitmap(game.width, game.height, Bitmap.Config.ARGB_8888)
        try {
            Canvas(frame).apply {
                drawColor(Color.rgb(24, 34, 46))
                drawText("REWARDS", 256f, 136f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    textSize = 42f
                    textAlign = Paint.Align.CENTER
                    color = Color.WHITE
                })
            }
            val step = Step("菜单", Kind.TAP_TEXT, x = 256, y = 118, text = "Wrong", manual = true,
                timeoutMs = 8765, onTimeout = TimeoutAction.SKIP_STEP, outcome = Outcome("下一页"))
            val script = Script(game, "演示", listOf(step))
            val result = compareTargets(host, script, 0, RecognitionRule.target(step), frame)
            assertFalse(result.original.success)
            assertTrue(result.options.any { it.rule.text.equals("REWARDS", ignoreCase = true) })
            val picture = result.options.single { it.rule.mode == MatchMode.IMAGE }
            assertTrue(requireNotNull(picture.rule.crop).bytes.isNotEmpty())
            for (candidate in result.options) {
                assertTrue(candidate.test.success)
                assertEquals(step.x, candidate.test.x)
                assertEquals(step.y, candidate.test.y)
                val revised = candidate.rule.applyTarget(step)
                assertEquals(step.outcome, revised.outcome)
                assertEquals(step.timeoutMs, revised.timeoutMs)
                assertEquals(step.onTimeout, revised.onTimeout)
            }
            // Retest a TAP_IMAGE draft. A generated template should work before being written to disk.
            val draft = picture.rule.applyTarget(step)
            val checked = compareTargets(host, script.copy(steps = listOf(draft)), 0, picture.rule, frame)
            assertTrue(checked.original.success)
            assertTrue(checked.options.any { it.rule.mode == MatchMode.TEXT })
            assertFalse(File(host.store.root, "scripts/${script.id}").exists())
        } finally { frame.recycle() }
    }
}
