package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.Surface
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.device.IGameDevice
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** The real player and OCR operate on synthetic screens. No device service is connected. */
class StepTimeoutPlaybackTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AutoApp
    private val folder = File(app.cacheDir, "step-timeouts-" + UUID.randomUUID())
    private val store = Store(folder)
    private val game = Game("example.optional", "示例", 520, 320)
    private val home = Step("核对主页", Kind.WAIT_TEXT, text = "HOME", timeoutMs = 6_000)
    private val button = Step("打开菜单", Kind.TAP_TEXT, x = 260, y = 160,
        text = "REWARDS", timeoutMs = 5_000, allowRetry = false)
    private val forbidden = Step("不应执行", Kind.STOP)
    private val visits = mutableListOf<String>()
    private val pauses = mutableListOf<String>()
    private val verified = mutableListOf<Boolean>()

    private fun page(title: String = "HOME", button: String = "REWARDS"): ByteArray {
        val bitmap = Bitmap.createBitmap(game.width, game.height, Bitmap.Config.ARGB_8888)
        try {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = 48f
                color = Color.WHITE
                textAlign = Paint.Align.CENTER
            }
            Canvas(bitmap).apply {
                drawColor(Color.rgb(24, 34, 46))
                drawText(title, 260f, 68f, paint)
                drawText(button, 260f, 183f, paint)
            }
            return ByteArrayOutputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            }
        } finally { bitmap.recycle() }
    }

    private val screen = object : com.konpaku.autoapp.device.SimulatedFrameDevice() {
        var bytes = page()
        var downs = 0
        var ups = 0
        override fun start(pkg: String, width: Int, height: Int, dpi: Int): Int = error("Unexpected launch")
        override fun stop() = Unit
        override fun destroy() = Unit
        override fun preview(surface: Surface?) = Unit
        override fun valid(pkg: String) = pkg == game.pkg
        override fun localFrame(pkg: String) = frame()
        override fun frame() = bytes
        override fun touch(action: Int, x: Int, y: Int, contact: Int): Boolean {
            if (action == 0) downs++
            if (action == 1) ups++
            return true
        }
    }

    private fun script(vararg steps: Step, mode: FailureMode = FailureMode.PAUSE) =
        Script(game, "测试", steps.toList(), recovery = Recovery(mode))

    private fun missing(action: TimeoutAction) = Step("等待活动", Kind.WAIT_TEXT,
        text = "EVENT", timeoutMs = 600, onTimeout = action)

    private fun player(): Player {
        lateinit var player: Player
        player = Player(screen, app.vision, store,
            onProgress = { _, _, name -> visits += name },
            onPause = { reason -> pauses += reason; player.stop() },
            onResult = { _, ok, _, _, _, _ -> verified += ok })
        return player
    }

    private fun assertReachedHome() {
        assertTrue(pauses.toString(), pauses.isEmpty())
        assertFalse(visits.toString(), forbidden.name in visits)
        assertTrue(visits.toString(), home.name in visits)
        assertEquals(true, verified.lastOrNull())
    }

    private fun playback(block: suspend () -> Unit) = runBlocking { withTimeout(20_000) { block() } }

    @After fun cleanup() { folder.deleteRecursively() }

    @Test fun missingOptionalButtonSurvivesSavingAndOverridesScriptStop() = playback {
        val optional = missing(TimeoutAction.SKIP_STEP).copy(kind = Kind.TAP_TEXT)
        val original = script(optional, home, mode = FailureMode.STOP)
        store.save(original)
        val saved = store.scripts().single()
        assertEquals(original, saved)
        player().play(saved)
        assertReachedHome()
        assertEquals(0, screen.downs)
    }

    @Test fun optionalButtonStillTapsAndOptionalWaitNeverBecomesItsRequiredResult() = playback {
        val optional = button.copy(onTimeout = TimeoutAction.SKIP_STEP)
        player().play(script(optional, missing(TimeoutAction.SKIP_STEP), home))
        assertReachedHome()
        assertEquals(1, screen.downs)
        assertEquals(1, screen.ups)
    }

    @Test fun missingBranchSkipsExactlyTwoFollowingStepsAndNeitherBranchRuns() = playback {
        val condition = missing(TimeoutAction.SKIP_NEXT).copy(kind = Kind.IF, otherwiseText = "CLOSED",
            yes = listOf(forbidden), no = listOf(forbidden), skipCount = 2)
        // The count refers to list positions, including disabled steps.
        player().play(script(condition, button.copy(enabled = false), forbidden, home))
        assertReachedHome()
        assertEquals(0, screen.downs)
    }

    @Test fun jumpSurvivesAnInsertedStepAndReportsTheActualDestination() = playback {
        val gate = missing(TimeoutAction.JUMP).copy(jumpBy = 2)
        val revised = script(gate, forbidden, home).insertSteps(1, 0, listOf(button))
        store.save(revised)
        player().play(store.scripts().single())
        assertReachedHome()
        assertTrue(visits.toString(), visits.any { "跳转至本层第 4 步" in it })
        assertEquals(0, screen.downs)
    }

    @Test fun jumpsStayWithinTheCurrentBranchOnEveryIteration() = playback {
        val gate = missing(TimeoutAction.JUMP).copy(jumpBy = 2)
        val checkpoint = home.copy(name = "分支结束")
        val branch = Step("判断", Kind.IF, text = "HOME", otherwiseText = "CLOSED",
            yes = listOf(gate, forbidden, checkpoint), no = listOf(forbidden))
        player().play(script(Step("循环", Kind.LOOP, count = 2, yes = listOf(branch)), home))
        assertReachedHome()
        assertEquals(2, visits.count { it == checkpoint.name })
    }

    @Test fun deletingTheDestinationPausesOnTimeoutWithoutExecutingTheReplacement() = playback {
        val gate = missing(TimeoutAction.JUMP).copy(jumpBy = 2)
        val revised = script(gate, forbidden, home, button).changeSelected(setOf(2)) { null }
        player().play(revised)
        assertTrue(pauses.toString(), pauses.single().contains("跳转目标已失效"))
        assertEquals(0, screen.downs)
        assertTrue(forbidden.name !in visits)
    }

    @Test fun skipInBranchCannotEscapeToTheParentLoopOrNextIteration() = playback {
        val optional = missing(TimeoutAction.SKIP_NEXT).copy(skipCount = 999)
        val condition = Step("判断主页", Kind.IF, text = "HOME", otherwiseText = "CLOSED",
            yes = listOf(optional, forbidden), no = listOf(forbidden))
        val check = home.copy(name = "核对本轮")
        player().play(script(Step("循环", Kind.LOOP, count = 2, yes = listOf(condition, check)), home))
        assertReachedHome()
        assertEquals(2, visits.count { it == optional.name })
        assertEquals(2, visits.count { it == check.name })
    }

    @Test fun skipScriptAbandonsRemainingRoundsAndStartsNextWithoutClaimingSuccess() = playback {
        val gate = missing(TimeoutAction.SKIP_SCRIPT)
        val first = script(gate, forbidden)
        player().playQueue(listOf(first to 3, script(home) to 1))
        assertReachedHome()
        assertEquals(1, visits.count { it == gate.name })
        assertEquals(listOf(false, true), verified)
        assertEquals(0, screen.downs)
    }

    @Test fun homeSkipRequiresHomeRecognitionBeforeNextPart() = playback {
        assertTrue(HomeGuard(game, store, app.vision).learn(screen).ready)
        val first = script(missing(TimeoutAction.HOME_SKIP), forbidden)
        player().playQueue(listOf(first to 1, script(home) to 1))
        assertReachedHome()
        val check = visits.indexOfFirst { it.contains("确认游戏主页") }
        assertTrue(visits.toString(), check in 0 until visits.indexOf(home.name))
        assertEquals(listOf(false, true), verified)
    }

    @Test fun missingEveryOptionalTargetDoesNotClaimCompletionOrTriggerAutoRecording() = playback {
        val player = player()
        val outcome = player.play(script(missing(TimeoutAction.SKIP_STEP)))
        assertTrue(outcome, outcome.contains("跳过"))
        assertTrue(player.skippedByRule)
        assertFalse(player.endpointVerified)
        assertEquals(listOf(false),verified)
        assertEquals(0, screen.downs)
        assertTrue(pauses.isEmpty())
    }

    @Test fun explicitStopEndsQueueBeforeNextScript() = playback {
        val first = script(missing(TimeoutAction.STOP), forbidden)
        val result = player().playQueue(listOf(first to 1, script(home) to 1))
        assertTrue(result, result.contains("停止"))
        assertTrue(pauses.isEmpty())
        assertTrue(home.name !in visits && forbidden.name !in visits)
    }

    @Test fun explicitPauseOverridesScriptStop() = playback {
        player().play(script(missing(TimeoutAction.PAUSE), forbidden, mode = FailureMode.STOP))
        assertTrue(pauses.single().contains("超时"))
        assertFalse(forbidden.name in visits)
    }

    @Test fun sentTapWithUnconfirmedResultMustPauseEvenWithScriptSkip() = playback {
        val pending = button.copy(outcome = Outcome(text = "INBOX"), timeoutMs = 2_000,
            onTimeout = TimeoutAction.SKIP_SCRIPT)
        player().playQueue(listOf(script(pending) to 1, script(home) to 1))
        assertTrue(pauses.single().contains("结果"))
        assertFalse(home.name in visits)
        assertEquals(1, screen.downs)
        assertEquals(1, screen.ups)
    }

    @Test fun loadingIsNotProofThatAnOptionalButtonIsAbsent() = playback {
        screen.bytes = page("Loading", "")
        player().play(script(missing(TimeoutAction.SKIP_STEP).copy(kind = Kind.TAP_TEXT), forbidden))
        assertEquals(1, pauses.size)
        assertFalse(forbidden.name in visits)
        assertEquals(0, screen.downs)
    }

    @Test fun loginScreenCannotBeSkippedAsAnAbsentTarget() = playback {
        screen.bytes = ByteArray(0)
        player().play(script(missing(TimeoutAction.SKIP_STEP), forbidden))
        assertTrue(pauses.single().contains("登录"))
        assertFalse(forbidden.name in visits)
    }

    @Test fun trialAlwaysReportsMissingTargetRatherThanAutoSkipping() = playback {
        player().play(script(missing(TimeoutAction.SKIP_STEP)), trial = 0)
        assertTrue(pauses.single().contains("超时"))
    }

    @Test fun debugReportsMissingTargetBeforeNextBreakpoint() = playback {
        player().playDebug(script(missing(TimeoutAction.SKIP_STEP), home), setOf(1))
        assertTrue(pauses.single().contains("超时"))
        assertFalse(home.name in visits)
    }
}
