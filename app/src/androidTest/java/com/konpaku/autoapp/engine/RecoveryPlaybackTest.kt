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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Synthetic screens only. The service never opens an app or forwards a real touch. */
class RecoveryPlaybackTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AutoApp
    private val folder = File(app.cacheDir, "recovery-" + UUID.randomUUID())
    private val store = Store(folder)
    private val game = Game("example.recovery", "回放", 520, 320)
    private val guard = HomeGuard(game, store, app.vision)
    private val home = page("HOME", "REWARDS")
    private val miss = Script(game, "过期活动", listOf(
        Step("等待活动", Kind.WAIT_TEXT, text = "Absent", timeoutMs = 350)),
        recovery = Recovery(FailureMode.HOME_SKIP))
    private val next = Script(game, "下一项", listOf(
        Step("核对主页", Kind.WAIT_TEXT, text = "HOME", timeoutMs = 6_000)))
    private val queue = listOf(miss to 1, next to 1)
    private val screen = object : com.konpaku.autoapp.device.SimulatedFrameDevice() {
        var bytes = home
        var taps = 0
        var downs = 0
        var landing = home
        override fun start(pkg: String, width: Int, height: Int, dpi: Int): Int = error("Unexpected launch")
        override fun stop() = Unit
        override fun destroy() = Unit
        override fun preview(surface: Surface?) = Unit
        override fun valid(pkg: String) = pkg == game.pkg
        override fun localFrame(pkg: String) = frame()
        override fun frame(): ByteArray = bytes
        override fun touch(action: Int, x: Int, y: Int, contact: Int): Boolean {
            if (action == 0) downs++
            if (action == 1) { taps++; bytes = landing }
            return true
        }
    }

    private fun page(title: String, lower: String): ByteArray {
        val bitmap = Bitmap.createBitmap(game.width, game.height, Bitmap.Config.ARGB_8888)
        return try {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = 48f
                color = Color.WHITE
                textAlign = Paint.Align.CENTER
            }
            Canvas(bitmap).apply {
                drawColor(Color.rgb(24, 34, 46))
                drawText(title, 260f, 68f, paint)
                drawText(lower, 260f, 183f, paint)
            }
            ByteArrayOutputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            }
        } finally { bitmap.recycle() }
    }

    @After fun cleanup() { folder.deleteRecursively() }

    @Test fun refreshWhileLookingForTargetRejectsDownAndNeverStartsNextScript() = runBlocking {
        withTimeout(25_000) {
            val first = Script(game,"目标",listOf(Step("打开",Kind.TAP_TEXT,text="REWARDS",timeoutMs=6_000)))
            val started = mutableListOf<Int>()
            var dayValid = true
            var checked = 0
            val player = Player(screen,app.vision,store,onPause={ error(it) },
                onProgress={ _,_,_ -> dayValid=false })
            player.batchGuard.managed = true
            player.batchGuard.currentGameDay = { checked++; dayValid }
            val result = player.playQueue(listOf(first to 1,next to 1)) { i,_,_ -> started += i }
            assertTrue(result,result.contains("跨刷新时间"))
            assertEquals(1,checked)
            assertEquals(listOf(0),started)
            assertEquals(0,screen.downs)
            assertEquals(0,screen.taps)
        }
    }

    @Test fun recoveredBoundaryAppliesOnlyToFirstTaskAndKeepsLaterRounds() = runBlocking {
        withTimeout(25_000) {
            val first = Script(game,"中断",listOf(
                Step("入口",Kind.WAIT_TEXT,text="HOME",timeoutMs=6_000),
                Step("列表",Kind.WAIT_TEXT,text="REWARDS",timeoutMs=6_000)))
            store.save(first)
            store.save(next)
            val day = "2026-09-11"
            val journal = ProgressJournal(store) { day }
            journal.save(first,2,2,1,true)
            val boundary = requireNotNull(journal.read(first))
            val progress = mutableListOf<Pair<Int,Int>>()
            val completed = mutableListOf<Int>()
            val player = Player(screen,app.vision,store,onPause={ error(it) },
                onProgress={ round,step,_ -> progress += round to step },
                onResult={ i,ok,_,_,_,_ -> check(ok); completed += i })
            player.batchGuard.managed = true
            var claimed = 0
            player.trackProgress({ day },boundary) { _, point -> check(point==boundary); claimed++ }
            val result = player.playQueue(listOf(first to 2,next to 2)) { _,_,_ -> }
            assertTrue(result,result.startsWith("已完成"))
            assertEquals(1,claimed)
            assertEquals(listOf(0,1),completed)
            assertEquals(listOf(2 to 2,1 to 1,2 to 1),progress.distinct())
            assertNull(journal.read(first))
            assertEquals(0,screen.taps)
        }
    }

    @Test fun deferOnlyAtDoubleCheckedHomeAndNeverEnterTheNextSegment() = runBlocking {
        withTimeout(25_000) {
            guard.learn(screen)
            val flow = listOf(miss.copy(recovery=Recovery()) to 1,next to 1)
            val started = mutableListOf<Int>()
            val player = Player(screen,app.vision,store,onPause={ error(it) })
            player.batchGuard.managed = true
            player.batchGuard.allowHomeMiss = true
            val status = player.playQueue(flow) { i,_,_ -> started += i }
            assertTrue(status,status.startsWith("本游戏暂缓"))
            assertTrue(player.batchGuard.deferred)
            assertEquals(listOf(0),started)
            assertEquals(0,screen.taps)
        }
    }

    @Test fun similarButUnverifiedHomeStillPausesWhenDeferralIsEnabled() = runBlocking {
        withTimeout(25_000) {
            guard.learn(screen)
            screen.bytes = page("HOME","")
            val paused = CompletableDeferred<String>()
            val player = Player(screen,app.vision,store,onPause={ paused.complete(it) })
            player.batchGuard.managed = true
            player.batchGuard.allowHomeMiss = true
            val job = async { player.playQueue(listOf(miss.copy(recovery=Recovery()) to 1,next to 1)) { _,_,_ -> } }
            paused.await()
            player.stop()
            assertEquals("已停止",job.await())
            assertFalse(player.batchGuard.deferred)
            assertEquals(0,screen.taps)
        }
    }

    @Test fun skipFailedPartOnlyAfterSeeingLearnedHome() = runBlocking {
        withTimeout(20_000) {
            val learned = guard.learn(screen)
            assertTrue(learned.ready)
            assertEquals(learned, store.assist(game))
            val results = mutableListOf<Boolean>()
            val player = Player(screen, app.vision, store, onPause = { error(it) },
                onResult = { _, verified, _, _, _, _ -> results += verified })
            val result = player.playQueue(queue)
            assertTrue(result, result.contains("跳过"))
            assertEquals(listOf(false, true), results)
            assertTrue(store.file(miss, "failure.jpg").isFile)
            assertEquals(0, screen.taps)
        }
    }

    @Test fun sameHomeTitleWithoutSecondAnchorBlocksNextScript() = runBlocking {
        withTimeout(30_000) {
            guard.learn(screen)
            screen.bytes = page("HOME", "")
            val paused = CompletableDeferred<String>()
            val player = Player(screen, app.vision, store, onPause = { paused.complete(it) })
            val started = mutableListOf<Int>()
            val job = async { player.playQueue(queue) { index, _, _ -> started += index } }
            val reason = paused.await()
            assertTrue(reason, reason.contains("主页"))
            player.stop()
            assertEquals("已停止", job.await())
            assertEquals(listOf(0), started)
            assertTrue(store.lastResult(next).isEmpty())
            assertEquals(0, screen.taps)
        }
    }

    @Test fun timeoutStopNeverStartsSecondPart() = runBlocking {
        withTimeout(10_000) {
            val stop = miss.copy(recovery = Recovery(FailureMode.STOP, keepFailure = false))
            val player = Player(screen, app.vision, store, onPause = { error(it) })
            val result = player.playQueue(listOf(stop to 1, next to 1))
            assertTrue(result, result.contains("已停止") && result.contains("超时"))
            assertTrue(store.lastResult(next).isEmpty())
            assertFalse(store.file(stop, "failure.jpg").isFile)
            assertEquals(0, screen.taps)
        }
    }

    @Test fun loginMustPauseEvenWhenSkipIsEnabled() = runBlocking {
        withTimeout(15_000) {
            guard.learn(screen)
            screen.bytes = ByteArray(0)
            val paused = CompletableDeferred<String>()
            val player = Player(screen, app.vision, store, onPause = { paused.complete(it) })
            val job = async { player.playQueue(queue) }
            val reason = paused.await()
            assertTrue(reason, reason.contains("登录"))
            player.stop()
            assertEquals("已停止", job.await())
            assertTrue(store.lastResult(next).isEmpty())
            assertFalse(store.file(miss, "failure.jpg").isFile)
            assertEquals(0, screen.taps)
        }
    }

    @Test fun manualPopupPausesEvenWithAnUnderlyingTarget() = runBlocking {
        withTimeout(15_000) {
            store.saveAssist(game, GameAssist(popups = listOf(PopupRule("REWARDS","",kind=PopupKind.MANUAL))))
            val paused = CompletableDeferred<String>()
            val player = Player(screen, app.vision, store, onPause = { paused.complete(it) })
            val job = async { player.play(next) }
            assertTrue(paused.await().contains("按规则暂停"))
            player.stop()
            assertEquals("已停止", job.await())
            assertEquals(0, screen.taps)
        }
    }

    @Test fun repeatedConnectionFailureExhaustsOnlyTheRegisteredRetryBudget() = runBlocking {
        withTimeout(45_000) {
            val network = page("NETWORK ERROR", "RETRY")
            val helper = Script(game, "网络重试",listOf(Step("重试",Kind.TAP_TEXT,
                text="RETRY", before="retry.jpg", region=Region(130,110,390,210))))
            store.snapshot(helper,"retry.jpg",network)
            store.save(helper)
            val rule = PopupRule("NETWORK ERROR",helper.id,kind=PopupKind.NETWORK,limit=2,stepsDigest=helper.popupDigest())
            store.saveAssist(game, GameAssist(popups=listOf(rule)))
            screen.bytes = network
            screen.landing = network
            val paused = CompletableDeferred<String>()
            val player = Player(screen, app.vision, store, onPause = { paused.complete(it) })
            val job = async { player.play(next.copy(steps=listOf(next.steps.first().copy(timeoutMs=35_000)))) }
            val reason = paused.await()
            val labels = android.graphics.BitmapFactory.decodeByteArray(network,0,network.size).let { frame ->
                try { app.vision.read(frame).map { it.text to it.score } } finally { frame.recycle() }
            }
            assertTrue("pause=$reason taps=${screen.taps} fixture=$labels",reason.contains("已处理 2 次"))
            player.stop()
            assertEquals("已停止",job.await())
            assertEquals(2,screen.taps)
        }
    }

    @Test fun registeredPopupUsesScopedHelperOnceThenResumesOriginalStep() = runBlocking {
        withTimeout(15_000) {
            // REWARDS is the simulated popup title. A separate scene follows its dismissal.
            val popup = page("REWARDS", "任务")
            val helper = Script(game, "收起公告", listOf(Step("点击任务", Kind.TAP_TEXT,
                x = 260, y = 160, text = "任务", before = "before.jpg", region = Region(130, 110, 390, 210))))
            store.snapshot(helper, "before.jpg", popup)
            store.save(helper)
            store.saveAssist(game, GameAssist(popups = listOf(PopupRule("REWARDS", helper.id))))
            screen.bytes = popup
            screen.landing = page("HOME", "任务")
            val player = Player(screen, app.vision, store, onPause = { error(it) })
            assertEquals("已完成 1 轮", player.play(next))
            assertEquals(1, screen.taps)
        }
    }
}
