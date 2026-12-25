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
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Synthetic pages and an isolated store. Neither a game nor a real display is used. */
class LiveInsertionDeviceTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AutoApp
    private val folder = File(app.cacheDir,"insert-" + UUID.randomUUID())
    private val store = Store(folder)
    private val game = Game("example.insert","测试",520,320)
    private val home = page("HOME","MAIL")
    private val modal = page("EVENT","REWARDS")
    private val wait = Step("主页",Kind.WAIT_TEXT,text="HOME",timeoutMs=6_000)
    private val mail = Step("邮件",Kind.WAIT_TEXT,text="MAIL",timeoutMs=6_000)
    private val close = Step("消除遮挡",Kind.TAP_TEXT,text="REWARDS",x=260,y=165,before="before.png")
    private val journal = ProgressJournal(store) { "today" }
    private val screen = object : com.konpaku.autoapp.device.SimulatedFrameDevice() {
        @Volatile var bytes = home
        @Volatile var valid = true
        var nextFrame: ByteArray? = null
        var down = 0
        var onDown = {}
        override fun start(pkg: String, width: Int, height: Int, dpi: Int): Int = error("no launch")
        override fun stop() = Unit
        override fun destroy() = Unit
        override fun preview(surface: Surface?) = Unit
        override fun valid(pkg: String) = valid && game.pkg == pkg
        override fun localFrame(pkg: String) = frame()
        override fun frame(): ByteArray = bytes.also { nextFrame?.let { bytes = it; nextFrame = null } }
        override fun touch(action: Int, x: Int, y: Int, contact: Int): Boolean {
            if (action == 0) { down++; onDown() }
            if (action == 1) bytes = home
            return true
        }
    }

    private fun page(title: String, lower: String): ByteArray {
        val bmp = Bitmap.createBitmap(game.width,game.height,Bitmap.Config.ARGB_8888)
        return try {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = 48f
                color = Color.WHITE
                textAlign = Paint.Align.CENTER
            }
            Canvas(bmp).apply {
                drawColor(Color.rgb(24,34,46))
                drawText(title,260f,68f,paint)
                drawText(lower,260f,183f,paint)
            }
            ByteArrayOutputStream().use { check(bmp.compress(Bitmap.CompressFormat.PNG,100,it)); it.toByteArray() }
        } finally { bmp.recycle() }
    }

    @After fun cleanup() { folder.deleteRecursively() }

    @Test fun liveInsertionSkipsManualDemonstrationButRunsOnNextRoundAndKeepsQueue() = runBlocking {
        withTimeout(40_000) {
            val source = Script(game,"第一段",listOf(wait.copy(timeoutMs=2_000)))
            val clip = Script(game,"补录",listOf(close))
            val tail = Script(game,"第二段",listOf(mail))
            store.save(source)
            store.snapshot(clip,close.before,modal)
            store.save(clip)
            screen.bytes = modal
            val paused = CompletableDeferred<String>()
            val queue = mutableListOf<String>()
            val player = Player(screen,app.vision,store,
                onPause = { check(paused.complete(it)) { it } },
                onProgress = { round,_,name -> if (round == 2 && name == close.name) screen.bytes = modal })
            player.trackProgress({ "today" })
            val run = async {
                player.playQueue(listOf(source to 2,tail to 1)) { _,script,_ -> queue += script.name }
            }
            val reason = paused.await()
            val point = checkNotNull(player.insertionPoint) { reason }
            assertEquals(1,point.round)
            assertTrue(runCatching { point.prepare(clip,true,store,app.vision,screen) }.isFailure)
            screen.bytes = home
            val merged = point.prepare(clip,true,store,app.vision,screen)
            store.save(merged)
            store.delete(clip)
            player.applyInsertion(point,merged)
            assertTrue(runCatching { player.applyInsertion(point,merged) }.isFailure)
            player.resume()
            assertEquals("已完成 2 段",run.await())
            assertEquals(listOf(source.name,tail.name),queue)
            assertEquals(1,screen.down)
            assertEquals(1,store.revisions(merged).size)
            assertNull(journal.read(merged))
        }
    }

    @Test fun nestedInsertionSkipsJustTheDemonstratedIteration() = runBlocking {
        withTimeout(40_000) {
            val target = wait.copy(timeoutMs = 2_000)
            val loop = Step("普通循环",Kind.LOOP,count = 2,yes = listOf(target))
            val source = Script(game,"补录",listOf(loop))
            val clip = Script(game,"新增",listOf(close))
            store.save(source)
            store.snapshot(clip,close.before,modal)
            store.save(clip)
            screen.bytes = modal
            val paused = CompletableDeferred<String>()
            val player = Player(screen,app.vision,store,onPause = { check(paused.complete(it)) { it } },
                onProgress = { _,_,name -> if (name == close.name) screen.bytes = modal })
            val run = async { player.play(source) }
            val reason = paused.await()
            val point = checkNotNull(player.insertionPoint) { reason }
            assertTrue(point.nested)
            screen.bytes = home
            val update = point.prepare(clip,false,store,app.vision,screen)
            player.applyInsertion(point,update)
            player.resume()
            assertEquals("已完成 1 轮",run.await())
            assertEquals(1,screen.down)
        }
    }

    @Test fun changingResultAfterTimeoutNeverSendsTheTapAgain() = runBlocking {
        withTimeout(40_000) {
            val tap = close.copy(outcome = Outcome("MISSING"), timeoutMs = 2_500, allowRetry = false)
            val source = Script(game,"修复",listOf(tap))
            store.snapshot(source,tap.before,modal)
            store.save(source)
            screen.bytes = modal
            val paused = CompletableDeferred<String>()
            val player = Player(screen,app.vision,store,onPause = { check(paused.complete(it)) { it } })
            val run = async { player.play(source) }
            val reason = paused.await()
            val point = checkNotNull(player.receiptPoint) { reason }
            assertEquals(1,screen.down)
            assertNull(player.insertionPoint)
            val marker = Outcome("HOME")
            point.verify(marker,screen,store,app.vision)
            player.reviseReceipt(point,marker,null)
            player.resume()
            assertEquals("已完成 1 轮",run.await())
            assertEquals(1,screen.down)
            assertEquals(source,store.scripts().single())
        }
    }

    @Test fun nestedRepairChecksPausedPageAndKeepsLoopPosition() = runBlocking {
        withTimeout(40_000) {
            val missing=mail.copy(text="OLD",timeoutMs=2500)
            val body=Step("普通循环",Kind.LOOP,count=2,yes=listOf(wait,missing))
            val branch=Step("条件",Kind.IF,text="HOME",otherwiseText="EVENT",yes=listOf(body),no=listOf(mail.copy()))
            val source=Script(game,"嵌套",listOf(branch))
            store.save(source)
            var prefixes=0
            var branches=0
            val paused=CompletableDeferred<String>()
            val player=Player(screen,app.vision,store,onPause={ check(paused.complete(it)) { it } },
                onProgress={ _,_,name ->
                    if(name==wait.name) prefixes++
                    if(name==branch.name) branches++
                })
            val run=async { player.play(source) }
            val reason=paused.await()
            val point=checkNotNull(player.insertionPoint) { reason }
            assertTrue(point.nested)
            val update=point.retarget(missing.copy(text="MAIL"))
            screen.bytes=page("OTHER","MAIL")
            assertTrue(runCatching { point.verifyEdit(update,screen,store,app.vision) }.isFailure)
            screen.bytes=home
            point.verifyEdit(update,screen,store,app.vision)
            store.save(update)
            player.useRepairedTarget(point,update)
            player.resume()
            assertEquals("已完成 1 轮",run.await())
            assertEquals(2,prefixes)
            assertEquals(1,branches)
            assertEquals(0,screen.down)
            assertEquals(update,store.scripts().single())
        }
    }

    @Test fun temporaryRepairResumesCurrentLookupAndPreservesStoredVersion() = runBlocking {
        withTimeout(25_000) {
            val original = mail.copy(text="OLD",timeoutMs=2000)
            val script = Script(game,"任务",listOf(wait,original))
            store.save(script)
            val paused=CompletableDeferred<String>()
            val player=Player(screen,app.vision,store,onPause={ check(paused.complete(it)) { it } })
            val run=async { player.play(script) }
            val reason = paused.await()
            val point = checkNotNull(player.insertionPoint) { reason }
            val update = point.retarget(original.copy(text="MAIL"))
            verifyNext(update,point.index,screen,store,app.vision)
            player.useRepairedTarget(point,update)
            assertTrue(runCatching { player.useRepairedTarget(point,update) }.isFailure)
            player.resume()
            assertEquals("已完成 1 轮",run.await())
            assertEquals(script,store.scripts().single())
            assertEquals(0,screen.down)
        }
    }

    @Test fun interruptionKeepsOnlyVerifiedProgressAndMixedFramesCannotResume() = runBlocking {
        withTimeout(30_000) {
            val script = Script(game,"恢复",listOf(wait,mail))
            store.save(script)
            lateinit var first: Player
            first = Player(screen,app.vision,store,onPause = { error(it) },
                onProgress = { round,index,_ -> if (round == 2 && index == 2) first.disconnected() })
            first.trackProgress({ "today" })
            assertEquals("已停止",first.play(script,2))
            val saved = checkNotNull(journal.read(script))
            assertEquals(2,saved.round)
            screen.nextFrame = modal
            val wrong = Player(screen,app.vision,store)
            wrong.trackProgress({ "today" },saved)
            assertTrue(runCatching { wrong.play(script,2) }.isFailure)
            assertEquals(saved,journal.read(script))
            screen.bytes = home
            val visited = mutableListOf<Pair<Int,Int>>()
            val resume = Player(screen,app.vision,store,onPause = { error(it) },
                onProgress = { round,index,_ -> visited += round to index })
            resume.trackProgress({ "today" },saved)
            assertEquals("已完成 2 轮",resume.play(script,2))
            assertEquals(listOf(2 to 2),visited)
            assertNull(journal.read(script))
            assertEquals(0,screen.down)
        }
    }

    @Test fun optInRelaunchVerifiesCheckpointWithoutReplayingRound() = runBlocking {
        withTimeout(25_000) {
            val script = Script(game,"自愈",listOf(wait,mail),recovery=Recovery(FailureMode.RESTART))
            store.save(script)
            var launches = 0
            var starts = 0
            val player = Player(screen,app.vision,store,onPause = { error(it) },
                onProgress = { _,_,name ->
                    if (name == wait.name) starts++
                    if (name == mail.name) screen.valid = false
                },relaunch = { launches++; screen.valid = true })
            player.trackProgress({ "today" })
            assertEquals("已完成 1 轮",player.play(script))
            assertEquals(1,launches)
            assertEquals(1,starts)
            assertEquals(0,screen.down)
        }
    }

    @Test fun lostDownAcknowledgementCannotExposeInsertionOrReplay() = runBlocking {
        withTimeout(20_000) {
            val script = Script(game,"不确定",listOf(close.copy(verifyResult=false)))
            store.snapshot(script,close.before,modal)
            store.save(script)
            screen.bytes = modal
            screen.onDown = { error("模拟派发中断") }
            val paused = CompletableDeferred<String>()
            val player = Player(screen,app.vision,store,onPause = { paused.complete(it) })
            val run = async { player.play(script) }
            assertTrue(paused.await().contains("模拟派发中断"))
            assertNull(player.insertionPoint)
            player.resume()
            assertTrue(run.await().contains("避免重复操作"))
            assertEquals(1,screen.down)
        }
    }
}
