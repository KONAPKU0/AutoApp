package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.view.Surface
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.Game
import com.konpaku.autoapp.data.ClickMode
import com.konpaku.autoapp.data.ClickPlan
import com.konpaku.autoapp.data.ListSearch
import com.konpaku.autoapp.data.ResultSense
import com.konpaku.autoapp.data.IncidentPhase
import com.konpaku.autoapp.data.Reports
import com.konpaku.autoapp.data.incidentFrames
import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Outcome
import com.konpaku.autoapp.data.Region
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step
import com.konpaku.autoapp.data.Store
import com.konpaku.autoapp.device.IGameDevice
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Real OCR and image matching on generated scenes. Touches only reach an in-memory stub. */
class OutcomePlaybackTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AutoApp
    private val root = File(app.cacheDir, "outcome-${UUID.randomUUID()}")
    private val store = Store(root)
    private val game = Game("example.outcome", "模拟游戏", 520, 320)
    private val menu = scene("任务")
    private val reward = scene("领取奖励")
    private val arrived = scene("", title = "REWARDS", marker = true)
    private val device = object : com.konpaku.autoapp.device.SimulatedFrameDevice() {
        val taps = mutableListOf<Long>()
        var nextFrame: () -> ByteArray = { menu }
        var onUp: () -> Unit = {}
        var checkedSinceFrame = false
        var validations = 0
        override fun start(pkg: String, width: Int, height: Int, dpi: Int): Int = error("Unexpected launch")
        override fun stop() = Unit
        override fun destroy() = Unit
        override fun preview(surface: Surface?) = Unit
        override fun valid(pkg: String): Boolean {
            validations++
            checkedSinceFrame = true
            return pkg == game.pkg
        }
        override fun localFrame(pkg: String) = frame()
        override fun frame() = nextFrame().also { checkedSinceFrame = false }
        override fun touch(action: Int, x: Int, y: Int, contact: Int): Boolean {
            if (action == 1) {
                taps.add(SystemClock.uptimeMillis())
                onUp()
            }
            return true
        }
    }

    private fun Bitmap.png() = try {
        ByteArrayOutputStream().use {
            check(compress(Bitmap.CompressFormat.PNG, 100, it))
            it.toByteArray()
        }
    } finally {
        recycle()
    }

    private fun scene(
        button: String,
        title: String = "HOME",
        background: Int = Color.rgb(24, 34, 46),
        marker: Boolean = false,
        loading: Boolean = false,
    ): ByteArray {
        val bitmap = Bitmap.createBitmap(game.width, game.height, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 48f
            textAlign = Paint.Align.CENTER
            color = Color.WHITE
        }
        Canvas(bitmap).apply {
            drawColor(background)
            drawText(title, 260f, 68f, paint)
            drawText(button, 260f, 183f, paint)
            if (loading) drawText("LOADING", 380f, 287f, paint)
            if (marker) drawCircle(416f, 240f, 22f, paint)
        }
        return bitmap.png()
    }

    private fun script(
        text: String = "任务",
        timeout: Long = 12_000,
        outcome: Outcome = Outcome(image = "result.png", region = Region(360, 184, 472, 296)),
    ): Script {
        val step = Step("点击$text", Kind.TAP_TEXT, x = 260, y = 162, text = text,
            timeoutMs = timeout, outcome = outcome)
        val script = Script(game, "验证最后一步", listOf(step))
        if (outcome.image.isNotEmpty()) {
            val bitmap = requireNotNull(BitmapFactory.decodeByteArray(arrived, 0, arrived.size))
            try {
                store.snapshot(script, outcome.image, Bitmap.createBitmap(bitmap, 384, 208, 64, 64).png())
            } finally {
                bitmap.recycle()
            }
        }
        store.save(script)
        return store.scripts().single().also { assertEquals(script, it) }
    }

    @Test fun listRetryWaitsForNewTitleAndOldButtonToDisappear() = runBlocking {
        withTimeout(25_000) {
            device.nextFrame = { if (device.taps.size < 2) reward else arrived }
            val result = Outcome(text="REWARDS", all=true,
                more=listOf(Outcome(text="领取奖励",sense=ResultSense.DISAPPEARS)))
            val action = Step("查找",Kind.TAP_TEXT,text="领取奖励",outcome=result,
                clicks=ClickPlan(ClickMode.UNTIL,4,400),listSearch=ListSearch(Region(10,80,500,286)))
            val task = Script(game,"测试",listOf(action))
            val player = Player(device,app.vision,store,onPause={ error(it) })
            assertEquals("已完成 1 轮",player.play(task))
            assertEquals(2,device.taps.size)
        }
    }

    @Test fun fixedCountRunsOnlyTheRequestedNumber() = runBlocking {
        withTimeout(15_000) {
            val step=Step("连点",Kind.TAP,x=260,y=160,verifyResult=false,
                clicks=ClickPlan(ClickMode.COUNT,3,150))
            Player(device,app.vision,store,onPause={ error(it) }).play(Script(game,"连点",listOf(step)))
            assertEquals(3,device.taps.size)
        }
    }

    @Test fun verifiedReplayFillsOnlyMissingPrimariesWithoutExtraScores() = runBlocking {
        withTimeout(30_000) {
            val task=script()
            store.replayEvidence.enabled=true
            device.nextFrame={ if (device.taps.isEmpty()) menu else arrived }
            Player(device,app.vision,store,onPause={ error(it) }).play(task)
            val row=OfflineSimulation(task,store,app.vision).run().rows.single()
            assertTrue(row.source.detail.startsWith("实跑留样"))
            assertTrue(row.result?.detail?.startsWith("实跑留样")==true)
            assertEquals(SimulationStatus.MATCH,row.source.status)
            assertEquals(SimulationStatus.MATCH,row.result?.status)
            assertEquals(0,row.tested)
            assertEquals(1,device.taps.size)
            assertEquals(task,store.scripts().single())
        }
    }

    @Test fun staleOriginalsKeepTheirFailuresWhenVerifiedEvidenceMatches() = runBlocking {
        withTimeout(30_000) {
            val base=script()
            val step=base.steps.single().copy(before="old.png",after="end.png")
            val task=base.copy(steps=listOf(step))
            store.snapshot(task,step.before,arrived)
            store.snapshot(task,step.after,menu)
            store.replayEvidence.enabled=true
            store.replayEvidence.save(task,com.konpaku.autoapp.data.StepAddress(0),step.outcome,menu,arrived)
            val row=OfflineSimulation(task,store,app.vision).run().rows.single()
            assertEquals(SimulationStatus.FAILED,row.source.status)
            assertEquals(SimulationStatus.FAILED,row.result?.status)
            assertEquals(2,row.notes.count { it.contains("实跑留样") })
            assertEquals(0,row.tested)
            assertTrue(device.taps.isEmpty())
        }
    }

    @After fun cleanup() { root.deleteRecursively() }

    @Test fun modeChangeVerifiesTheSwitchAndSkipsItOnTheSecondRun() = runBlocking {
        withTimeout(26_000) {
            val area = Region(140,105,380,216)
            val change = Step("切换并验证结果",Kind.TAP_TEXT,x=260,y=162,text="手动",
                region=area,outcome=Outcome(text="自动", region=area),timeoutMs=16_000)
            val manual = scene("手动")
            val auto = scene("自动")
            device.nextFrame = { if (device.taps.size<2) manual else auto }
            val flow=Script(game,"模式",listOf(change,change))
            store.save(flow)
            val player=Player(device,app.vision,store,onPause={ error(it) })
            assertEquals("已完成 1 轮",player.play(flow))
            assertEquals(2,device.taps.size)
        }
    }

    private val seriesStart = scene("领取奖励",title="任务")
    private val seriesPrize = scene("关闭",title="奖励")

    private fun recordedRewards(timeout: Long = 8_000): Script {
        fun tap(text: String, outcome: String, first: Boolean) = Step(text, Kind.TAP_TEXT,
            x = 260, y = 162, text = text, region = Region(80,110,440,210),
            before = if (first) "start.png" else "prize.png", after = if (first) "prize.png" else "start.png",
            timeoutMs = timeout, outcome = Outcome(outcome))
        val one = listOf(tap("领取奖励","关闭",true),tap("关闭","任务",false))
        val source = Script(game,"录制循环", one + one.map { it.copy(delayMs=120) })
        store.snapshot(source,"start.png",seriesStart)
        store.snapshot(source,"prize.png",seriesPrize)
        return source.recordedSeries().single().applyTo(source,2,ALL_CLAIMED).also { store.save(it) }
    }

    @Test fun recordedLoopOnlyStopsOnStableGlobalCompletion() = runBlocking {
        withTimeout(22_000) {
            val done = scene("已全部领取",title="任务")
            device.nextFrame = {
                when (device.taps.size) { 0 -> seriesStart; 1 -> seriesPrize; else -> done }
            }
            val player = Player(device, app.vision, store, onPause = { error(it) })
            assertEquals("已完成 1 轮",player.play(recordedRewards()))
            assertTrue(player.endpointVerified)
            assertEquals(2,device.taps.size)
        }
    }

    @Test fun recordedLoopPausesOnMissingButtonEvenIfOneRowIsClaimed() = runBlocking {
        withTimeout(12_000) {
            val row = scene("已领取",title="任务")
            device.nextFrame = { row }
            val paused = CompletableDeferred<String>()
            val player = Player(device,app.vision,store,onPause = { paused.complete(it) })
            val job = async { player.play(recordedRewards(2_500)) }
            paused.await()
            assertFalse(player.endpointVerified)
            player.stop()
            assertEquals("已停止",job.await())
            assertTrue(device.taps.isEmpty())
        }
    }

    @Test fun japaneseMenuWithCommunicationHintAndDelayedResult() = runBlocking {
        withTimeout(20_000) {
            val loading = scene("ミッション", title = "通信中")
            val ready = scene("ミッション")
            val page = scene("", title = "プレゼント")
            var frames = 0
            var feedback = 0
            device.nextFrame = {
                if (device.taps.isEmpty()) {
                    if (++frames <= 3) loading else ready
                } else if (++feedback < 3) ready else page
            }
            val player = Player(device, app.vision, store, onPause = { error(it) })
            val action = script("ミッション", outcome = Outcome(text = "プレゼント"))
            assertEquals("已完成 1 轮", player.play(action))
            assertTrue(frames > 3)
            assertTrue(feedback >= 4)
            assertEquals(1, device.taps.size)
        }
    }

    @Test fun alreadyVisibleResultCannotProveTheTapWorked() = runBlocking {
        withTimeout(10_000) {
            val message = CompletableDeferred<String>()
            val player = Player(device, app.vision, store, onPause = { message.complete(it) })
            val action = script(outcome = Outcome(text = "HOME"))
            val job = async { player.play(action) }
            assertTrue(message.await().contains("点击前"))
            player.stop()
            assertEquals("已停止", job.await())
            assertTrue(device.taps.isEmpty())
        }
    }

    @Test fun longPredelayChecksTheVirtualDisplayWithoutCaptureOrTouch() = runBlocking {
        withTimeout(14_000) {
            val loading = scene("任务", loading = true)
            val checks = mutableListOf<Int>()
            device.nextFrame = { loading }
            val wait = Step("等待加载开始",Kind.WAIT_TEXT,text="Loading",delayMs=5400L,timeoutMs=5000)
            val player = Player(device, app.vision, store, onPause={ error(it) }, onProgress={ _,_,message ->
                if (message.contains("操作前等待")) checks += device.validations
            })
            assertEquals("已完成 1 轮",player.play(Script(game,"等待提示",listOf(wait))))
            assertTrue(checks.size >= 2 && checks.last() > checks.first())
            assertTrue(player.framesRead > 0 && player.revisions == 0L)
            assertTrue(device.taps.isEmpty())
        }
    }

    @Test fun explicitWaitForLoadingIsStillObservable() = runBlocking {
        withTimeout(10_000) {
            val loading = scene("任务", loading = true)
            device.nextFrame = { loading }
            val wait = Step("等待加载开始", Kind.WAIT_TEXT, text = "Loading", timeoutMs = 5_000)
            val player = Player(device, app.vision, store, onPause = { error(it) })
            assertEquals("已完成 1 轮", player.play(Script(game, "等待提示", listOf(wait))))
            assertTrue(device.taps.isEmpty())
        }
    }

    @Test fun visibleButtonWaitsForCornerLoadingHintToClear() = runBlocking {
        withTimeout(20_000) {
            val loading = scene("任务", loading = true)
            var beforeTap = 0
            device.nextFrame = {
                when {
                    device.taps.isNotEmpty() -> arrived
                    ++beforeTap <= 4 -> loading
                    else -> menu
                }
            }
            val player = Player(device, app.vision, store, onPause = { error(it) })
            assertEquals("已完成 1 轮", player.play(script()))
            assertTrue("Tap sent while Loading was visible", beforeTap > 4)
            assertEquals(1, device.taps.size)
        }
    }

    @Test fun finalTapMustWaitForItsResultEvenWithoutALoadingLabel() = runBlocking {
        withTimeout(20_000) {
            val transition = scene("", title = "")
            var samples = 0
            device.nextFrame = {
                when {
                    device.taps.isEmpty() -> menu
                    ++samples < 3 -> transition
                    else -> arrived
                }
            }
            val player = Player(device, app.vision, store, onPause = { error(it) })
            assertEquals("已完成 1 轮", player.play(script(outcome = Outcome(text = "REWARDS"))))
            assertTrue("Player returned before the result appeared", samples >= 3)
            assertEquals(1, device.taps.size)
        }
    }

    @Test fun ignoredNavigationTapRetriesOnlyAfterWaitingOnTheOriginalScreen() = runBlocking {
        withTimeout(20_000) {
            device.nextFrame = { if (device.taps.size < 2) menu else arrived }
            val player = Player(device, app.vision, store, onPause = { error(it) })
            assertEquals("已完成 1 轮", player.play(script()))
            assertEquals(2, device.taps.size)
            assertTrue("Repeated too soon", device.taps[1] - device.taps[0] >= 2_500L)
        }
    }

    @Test fun smallResultOnTheLastFrameBeforeRetryPreventsDuplicateTap() = runBlocking {
        withTimeout(20_000) {
            // The polling frame starts with a display check. Its immediate follow-up is the
            // pre-touch guard. Change only a 44 px icon on that frame, leaving the button intact.
            val marked = scene("任务", marker = true)
            var visible = false
            device.nextFrame = {
                if (device.taps.isNotEmpty() && !device.checkedSinceFrame) visible = true
                if (visible) marked else menu
            }
            val player = Player(device, app.vision, store, onPause = { error(it) })
            assertEquals("已完成 1 轮", player.play(script()))
            assertTrue(visible)
            assertEquals(1, device.taps.size)
        }
    }

    @Test fun pauseAtFingerUpDisablesNavigationRetriesOnResume() = runBlocking {
        withTimeout(20_000) {
            val requested = CompletableDeferred<Unit>()
            val timedOut = CompletableDeferred<String>()
            val player = Player(device, app.vision, store, onPause = { timedOut.complete(it) })
            device.onUp = {
                if (device.taps.size == 1) {
                    player.pause()
                    requested.complete(Unit)
                }
            }
            // Leave the exact same menu on screen past the normal retry interval.
            val navigate = script(timeout = 4_700)
            val job = async { player.play(navigate) }
            requested.await()
            player.awaitPaused()
            assertFalse(job.isCompleted)
            player.resume()
            val reason = timedOut.await()
            assertTrue(reason, reason.contains("超时"))
            player.stop()
            assertEquals("已停止", job.await())
            assertEquals(1, device.taps.size)
        }
    }

    @Test fun unchangedRewardTimesOutThenResumesObservationWithoutAnotherTap() = runBlocking {
        withTimeout(20_000) {
            val paused = CompletableDeferred<String>()
            val player = Player(device, app.vision, store, onPause = { paused.complete(it) })
            val claim = script("领取奖励", timeout = 4_700)
            var showResult = false
            var resumedSamples = 0
            device.nextFrame = { if (showResult && ++resumedSamples >= 3) arrived else reward }
            val job = async { player.play(claim) }
            val reason = paused.await()
            assertTrue(reason, reason.contains("超时"))
            assertFalse(job.isCompleted)
            assertEquals(1, device.taps.size)
            assertTrue(store.file(claim, "failure.jpg").isFile)
            val strip=store.incidentFrames(claim,requireNotNull(Reports.latest(store,claim)))
            assertTrue(strip.any { it.mark.phase == IncidentPhase.VERIFY })
            assertTrue(strip.any { it.mark.phase == IncidentPhase.DOWN && it.mark.x != null })
            showResult = true
            player.resume()
            assertEquals("已完成 1 轮", job.await())
            assertTrue(resumedSamples >= 3)
            assertEquals(1, device.taps.size)
        }
    }

    @Test fun manualPauseDuringVerificationRetainsThePendingReward() = runBlocking {
        withTimeout(20_000) {
            val player = Player(device, app.vision, store, onPause = { error(it) })
            val requested = CompletableDeferred<Unit>()
            var afterTap = 0
            device.nextFrame = {
                when {
                    device.taps.isEmpty() -> reward
                    ++afterTap == 1 -> {
                        player.pause()
                        requested.complete(Unit)
                        reward
                    }
                    afterTap < 4 -> reward
                    else -> arrived
                }
            }
            val claim = script("领取奖励")
            val job = async { player.play(claim) }
            requested.await()
            player.awaitPaused()
            assertFalse(job.isCompleted)
            player.resume()
            assertEquals("已完成 1 轮", job.await())
            assertTrue(afterTap >= 4)
            assertEquals(1, device.taps.size)
        }
    }

    @Test fun sameButtonOnAnotherPageMustNotBeRetriedOrTreatedAsSuccess() = runBlocking {
        withTimeout(20_000) {
            val other = scene("任务", title = "PROFILE", background = Color.rgb(145, 58, 18))
            device.nextFrame = { if (device.taps.isEmpty()) menu else other }
            val paused = CompletableDeferred<Unit>()
            val player = Player(device, app.vision, store, onPause = { paused.complete(Unit) })
            val navigate = script(timeout = 4_700)
            val job = async { player.play(navigate) }
            paused.await()
            assertFalse(job.isCompleted)
            player.stop()
            assertEquals("已停止", job.await())
            assertEquals(1, device.taps.size)
        }
    }
}
