package com.konpaku.autoapp.device

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.Surface
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.ai.FailureInspector
import com.konpaku.autoapp.ai.confirmRepair
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.FrameMatcher
import com.konpaku.autoapp.engine.Player
import com.konpaku.autoapp.engine.verifyLive
import com.konpaku.autoapp.engine.ResumePoint
import com.konpaku.autoapp.engine.learnState
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/** Nonuniform, asymmetric patterns support the same colour and grayscale matching used in replay. */
private fun sampleMarker(background: Int, draw: Canvas.(Paint) -> Unit): ByteArray {
    val bitmap = Bitmap.createBitmap(112, 40, Bitmap.Config.ARGB_8888)
    return try {
        bitmap.eraseColor(background)
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        draw(Canvas(bitmap), ink)
        ByteArrayOutputStream().also { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            .toByteArray()
    } finally { bitmap.recycle() }
}

/** All fixture data stays under a throwaway cache. This has no path to the user's scripts. */
internal suspend fun localCheck(host:AutoApp): List<ScreenCheck> = withContext(Dispatchers.IO) {
    val results = mutableListOf<ScreenCheck>()
    val dir = File(host.cacheDir, "verify-"+UUID.randomUUID())
    try {
        val words = host.vision.selfTest()
        val count = words.count { it.key==it.value }
        results += ScreenCheck("四语 OCR", count == 4, "示例文字 $count / 4")
        val storage = Store(dir)
        val game = Game("local.check","示例游戏")
        val script = Script(game,"状态识别",listOf(Step("确认完成",Kind.IF,image="available.png",otherwiseImage="none.png")))
            .learnState(0,ImageMarker("full.png", Region(100,100,310,180)))
        storage.saveGames(listOf(game))
        storage.save(script)
        storage.saveFlow(FlowPlan(game,"演示",parts=listOf(FlowPart(script.id))))
        storage.snapshot(script, "available.png", sampleMarker(Color.rgb(18, 87, 162)) { ink ->
            drawCircle(20f, 20f, 14f, ink)
            drawRect(46f, 8f, 104f, 17f, ink)
            drawRect(46f, 24f, 71f, 32f, ink)
        })
        storage.snapshot(script, "none.png", sampleMarker(Color.rgb(88, 35, 106)) { ink ->
            drawRect(9f, 16f, 66f, 24f, ink)
            drawCircle(90f, 20f, 12f, ink)
        })
        storage.snapshot(script, "full.png", sampleMarker(Color.rgb(18, 105, 61)) { ink ->
            drawRect(33f, 5f, 43f, 35f, ink)
            drawRect(56f, 12f, 67f, 35f, ink)
            drawRect(83f, 25f, 102f, 35f, ink)
        })
        fun <T> pageWith(name:String?, action:(Bitmap)->T): T {
            val page = Bitmap.createBitmap(game.width,game.height,Bitmap.Config.ARGB_8888)
            return try {
                page.eraseColor(0xff282d30.toInt())
                if (name!=null) {
                    val template=BitmapFactory.decodeFile(storage.file(script,name).path)
                    try { Canvas(page).drawBitmap(template,122f,118f,null) } finally { template.recycle() }
                }
                action(page)
            } finally { page.recycle() }
        }
        val matcher = FrameMatcher(script,storage,host.vision)
        fun recognize(name:String?) = pageWith(name) { matcher.find(script.steps.single(),it,emptyList())?.positive }
        val correct = recognize("available.png")==true && recognize("none.png")==false &&
            recognize("full.png")==false && recognize(null)==null
        results+=ScreenCheck("多状态识别",correct,if(correct)"可领、两种已领、未知画面均判定正确" else "模板或分支不符合预期")
        val archive = LibraryArchive(storage,DailyLedger(File(dir,"ledger")))
        val zip=ByteArrayOutputStream().also { archive.export(it) }.toByteArray()
        val restored = Store(File(dir,"copy"))
        val importer = LibraryArchive(restored,DailyLedger(File(restored.root,"ledger")))
        importer.inspect(zip.inputStream()) { file ->
            val options=BitmapFactory.Options().apply {inJustDecodeBounds=true}
            BitmapFactory.decodeFile(file.path, options)
            check(options.outWidth>0 && options.outHeight>0)
        }.use { importer.install(it) }
        val equal = restored.scripts()==listOf(script) && restored.flows()==storage.flows() &&
            restored.file(script,"full.png").readBytes().contentEquals(storage.file(script,"full.png").readBytes())
        results+=ScreenCheck("备份往返",equal,if(equal)"示例脚本、流程和图片恢复一致" else "恢复内容不一致")
        fun sample(asset:String,loading:Boolean=false) = pageWith(asset) { page ->
            if (loading) Canvas(page).drawText("LOADING",940f,638f,Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize=48f
                color=android.graphics.Color.WHITE
            })
            ByteArrayOutputStream().also { check(page.compress(Bitmap.CompressFormat.PNG,100,it)) }.toByteArray()
        }
        val replay = withTimeoutOrNull(20_000) {
            verifyReplay(host, restored, script, sample("available.png",true), sample("available.png"), sample("full.png"))
        } == true
        results += ScreenCheck("模拟回放",replay,if(replay) "加载后点击 1 次，结果核对 2 轮通过" else "未能验证加载等待、点击次数或结果")
        var phase="保存样例"
        val relocated=runCatching {
            val old=Script(game,"移位样例",listOf(Step("检查目标",Kind.WAIT_IMAGE,
                image="old.png",region=Region(820,310,1110,520))))
            val tile=storage.file(script,"available.png").readBytes()
            storage.snapshot(old,"old.png",tile)
            storage.save(old)
            storage.failure(old,1,"检查目标 · 等待目标超时",sample("available.png"))
            phase="读取诊断"
            val record=requireNotNull(Reports.latest(storage,old))
            val evidence=FailureInspector(storage,host.vision).inspect(old,record)
            try {
                phase=if (evidence.stale) "脚本时间校验" else "定位候选 · "+evidence.diagnosis.target.explanation
                val proposed=requireNotNull(evidence.repair)
                phase="保存候选"
                val edited=storage.confirmRepair(old,record,evidence.diagnosis,proposed)
                phase="重新匹配"
                val valid=pageWith("available.png") {
                    FrameMatcher(edited,storage,host.vision).find(edited.steps.single(),it,emptyList())!=null
                }
                check(valid)
                phase="历史恢复"
                val rollback=storage.restore(edited,storage.revisions(edited).first())
                val previous=rollback.steps.single()
                check(previous.copy(image="old.png")==old.steps.single() &&
                    storage.file(rollback,previous.image).readBytes().contentEquals(tile))
                phase="重复排除"
                pageWith("available.png") {
                        val template=BitmapFactory.decodeByteArray(tile,0,tile.size)
                        try {
                            Canvas(it).drawBitmap(template,780f,210f,null)
                            host.vision.uniqueShape(it,template)==null
                        } finally { template.recycle() }
                    }
            } finally { evidence.failure?.recycle(); evidence.recorded?.recycle() }
        }.getOrElse { phase+=" · "+it.javaClass.simpleName; false }
        results+=ScreenCheck("目标修复",relocated,if(relocated)"移位重定位、重复排除和历史恢复通过" else "$phase 未通过")
        val resumed=withTimeoutOrNull(20_000) {
            try { verifyInterruption(host,restored,script,sample("full.png")) }
            catch(cancel:CancellationException) { throw cancel }
            catch(_:Exception) { false }
        }==true
        results+=ScreenCheck("断点恢复",resumed,if(resumed)"中断后拦截错误画面，连续两次核对再续跑" else "断点与实时画面未能完成核对")
        results += recordingCheck(host.vision,restored)
        results += checkQueue(restored,script,host.vision,sample("full.png"))
    } finally {
        dir.deleteRecursively()
        host.vision.releaseWorkBuffers()
    }
    results
}

/** The production player sees an in-memory device only. The restored demo assets provide
 * the button and completion marker. This path neither binds Shizuku nor targets a real app. */
private suspend fun verifyReplay(host: AutoApp, store: Store, script: Script,
                                 loading: ByteArray, ready: ByteArray, done: ByteArray): Boolean {
    var waited = false
    var reads = 0
    var taps = 0
    var released = false
    val verified = mutableListOf<Int>()
    val rounds = mutableListOf<Int>()
    val simulated = object : com.konpaku.autoapp.device.SimulatedFrameDevice() {
        override fun start(pkg:String,width:Int,height:Int,dpi:Int): Int = error("仅供离线测试")
        override fun stop() = Unit
        override fun destroy() = Unit
        override fun preview(surface: Surface?) = Unit
        override fun valid(pkg:String) = pkg == script.game.pkg
        override fun localFrame(pkg: String) = frame()
        override fun frame() = when {
            taps > 0 -> done
            reads++ == 0 -> loading
            else -> ready
        }
        override fun touch(action:Int,x:Int,y:Int,contact:Int): Boolean = when (action) {
            0 -> waited && taps==0 && x in 100..310 && y in 100..180
            1 -> ++taps == 1
            3 -> { released=true; true }
            else -> false
        }
    }
    val tap = script.copy(steps=listOf(Step("打开示例", Kind.TAP_IMAGE, image="available.png",
        outcome=Outcome(image="full.png"))))
    lateinit var player: Player
    player = Player(simulated,host.vision,store,
        onProgress={ round,_,message ->
            if (message.endsWith("等待加载结束")) waited=true
            if (message==script.steps.single().name) rounds.add(round)
        },
        onPause={ player.stop() },
        onResult={ index,ok,_,_,_,_ -> if(ok) verified.add(index) })
    player.playQueue(listOf(tap to 1,script to 2))
    return waited && taps==1 && released && rounds==listOf(1,2) && verified==listOf(0,1)
}

private suspend fun verifyInterruption(host:AutoApp, store:Store, original:Script, image:ByteArray) = coroutineScope {
    val demo=original.copy(steps=listOf(Step("观察标志",Kind.WAIT_IMAGE,image="full.png")))
    val paused = CompletableDeferred<Unit>()
    val live = java.util.concurrent.atomic.AtomicBoolean(false)
    val touches = java.util.concurrent.atomic.AtomicInteger()
    val reads = java.util.concurrent.atomic.AtomicInteger()
    val remote=object:com.konpaku.autoapp.device.SimulatedFrameDevice() {
        override fun start(pkg:String,width:Int,height:Int,dpi:Int):Int=error("仅供离线测试")
        override fun stop()=Unit
        override fun destroy()=Unit
        override fun preview(surface: Surface?)=Unit
        override fun valid(pkg:String)=pkg==demo.game.pkg
        override fun localFrame(pkg: String) = frame()
        override fun frame():ByteArray? = if(live.get()) image.also { reads.incrementAndGet() } else null
        override fun touch(action:Int,x:Int,y:Int,contact:Int):Boolean {
            if(action!=3) touches.incrementAndGet()
            return action==3
        }
    }
    val player=Player(remote,host.vision,store,onPause={ if(!paused.complete(Unit)) error("重复暂停") })
    val play=async { player.play(demo) }
    try {
        paused.await()
        val point=checkNotNull(player.pausedPoint)
        live.set(true)
        val rejected=try {
            point.copy(marker=Outcome(image="available.png")).verifyLive(demo,remote,store,host.vision)
            false
        } catch (_:IllegalStateException) { true }
        check(rejected && point.mode==ResumePoint.Mode.WAIT)
        reads.set(0)
        point.verifyLive(demo,remote,store,host.vision)
        check(reads.get()==2)
        player.confirmPoint(point)
        player.resume()
        play.await().startsWith("已完成") && touches.get()==0 && reads.get()>2
    } finally { player.stop() }
}

/** Foreground preflight only. No touch injection, recognition, image writes or AI calls. */
internal suspend fun inspectDisplay(device: IGameDevice, game: Game): ScreenCheck = withContext(Dispatchers.IO) {
    val start = android.os.SystemClock.elapsedRealtime()
    val result = try {
        val id = device.start(game.pkg,game.width,game.height,game.dpi)
        if (id == DISPLAY_BUSY) throw DisplayBusyException()
        check(id>0) { "虚拟屏启动失败" }
        val samples = DisplaySamples()
        val deadline = android.os.SystemClock.elapsedRealtime() + 45_000L
        while (!samples.ready && android.os.SystemClock.elapsedRealtime() < deadline) {
            delay(650)
            check(device.valid(game.pkg)) { "目标窗口已切换" }
            val bytes=device.frame()
            if (bytes==null) { samples.observe(null); continue }
            check(bytes.isNotEmpty()) { "需要人工处理，请单独打开游戏" }
            val bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.size)
            if (bitmap==null) { samples.observe(null); continue }
            try {
                check(bitmap.width==game.width && bitmap.height==game.height) { "画面尺寸不符" }
                val sample=List(576) { i->bitmap.getPixel((i%32)*bitmap.width/32,(i/32)*bitmap.height/18) }
                samples.observe(sample)
            } finally { bitmap.recycle() }
        }
        check(samples.ready) { samples.issue() }
        check(device.valid(game.pkg)) { "目标窗口已切换" }
        val ms=android.os.SystemClock.elapsedRealtime()-start
        ScreenCheck(game.name,true,"${game.width} × ${game.height} · 连续采集 3 次 · $ms ms")
    } catch (e: CancellationException) { throw e }
    catch (e: IllegalStateException) { ScreenCheck(game.name,false,e.message.orEmpty().take(64)) }
    catch (_: Exception) { ScreenCheck(game.name,false,"设备服务或画面读取失败") }
    finally { device.stop() }
    check(!device.valid(game.pkg)) { "上一个虚拟屏未释放" }
    result
}
