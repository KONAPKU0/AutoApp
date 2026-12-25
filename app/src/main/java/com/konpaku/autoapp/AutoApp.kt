package com.konpaku.autoapp

import android.app.Application
import android.content.Intent
import android.view.Surface
import androidx.compose.runtime.*
import com.konpaku.autoapp.ai.Assistant
import com.konpaku.autoapp.ai.confirmDiagnosticFix
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.device.DISPLAY_BUSY
import com.konpaku.autoapp.device.DisplayBusyException
import com.konpaku.autoapp.engine.Player
import com.konpaku.autoapp.engine.DebugPoint
import com.konpaku.autoapp.engine.TrialSection
import com.konpaku.autoapp.engine.RepairSession
import com.konpaku.autoapp.engine.TemplateCorrection
import com.konpaku.autoapp.engine.InsertionPoint
import com.konpaku.autoapp.engine.ReceiptPoint
import com.konpaku.autoapp.engine.LiveNotice
import com.konpaku.autoapp.engine.LiveNoticeLearning
import com.konpaku.autoapp.engine.ProgressJournal
import com.konpaku.autoapp.engine.VerifiedProgress
import com.konpaku.autoapp.engine.prepare
import com.konpaku.autoapp.engine.retarget
import com.konpaku.autoapp.engine.verifyNext
import com.konpaku.autoapp.engine.scanLayout
import com.konpaku.autoapp.engine.requireSameProof
import com.konpaku.autoapp.engine.startingAt
import com.konpaku.autoapp.engine.learnState
import com.konpaku.autoapp.recorder.Analyzer
import com.konpaku.autoapp.recorder.Recorder
import com.konpaku.autoapp.vision.Vision
import kotlinx.coroutines.*
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class AutoApp : Application() {
    private val ui = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val input = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    val store by lazy { Store(this) }
    internal val clipboard by lazy { StepClipboard(File(cacheDir,"clipboard")) }
    internal val edits = EditStack()
    val ledger by lazy { DailyLedger(File(store.root,"ledger")) }
    internal val scheduler by lazy { BatchScheduler(this) }
    internal val scheduledPin by lazy { ScheduledPinStore(this) }
    internal var checkingDevice = false
    internal var configuringBatch = false
    internal var preparingAlarm = false
        private set
    private var alarmCancelled = false
    internal val availableForSchedule get() = !active && !checkingDevice && !configuringBatch &&
        !preparingAlarm && game == null && busy.isBlank() && draftFlow == null && screen != "编辑"
    private var cancelBatch = false
    private var manualStop = false
    internal val idle = IdleSession()
    internal val displayPrefs by lazy { getSharedPreferences("display", MODE_PRIVATE) }
    val link by lazy { DeviceLink(this) { ui.launch { disconnected() } } }
    val vision by lazy { Vision(this) }
    val assistant by lazy { Assistant(this) }
    var games by mutableStateOf(emptyList<Game>())
    var scripts by mutableStateOf(emptyList<Script>())
    var flows by mutableStateOf(emptyList<FlowPlan>())
    var flowLast by mutableStateOf(emptyMap<String,String>())
    var draftFlow by mutableStateOf<FlowPlan?>(null)
    private var originalFlow: FlowPlan? = null
    private var returnPage = "流程"
    private var addRecordingAsLaunch: Boolean? = null
    private data class EditCapture(val script: Script, val index: Int, val count: Int)
    private var editCapture: EditCapture? = null
    var askDiscard by mutableStateOf(false)
    var renameRecorded by mutableStateOf<String?>(null)
    internal var reviewAfterRecording by mutableStateOf<String?>(null)
    internal var updateInspection by mutableStateOf<Pair<Script,StepAddress?>?>(null)
    internal var recentRecordingId by mutableStateOf<String?>(null)
    val recordingForFlow get() = addRecordingAsLaunch != null
    var runningFlow by mutableStateOf<FlowPlan?>(null)
        private set
    var last by mutableStateOf(emptyMap<String,String>())
    var game by mutableStateOf<Game?>(null)
    internal var simpleHome by mutableStateOf(true)
        private set
    internal val homeScreen get() = if (simpleHome) "今日" else "游戏"
    var screen by mutableStateOf("游戏")
    var editing by mutableStateOf<Script?>(null)
    internal var incidentEdit by mutableStateOf<Pair<Script,Int>?>(null)
    var busy by mutableStateOf("")
    var notice by mutableStateOf("")
    var status by mutableStateOf("")
    var paused by mutableStateOf(false)
    internal var uiResumed = false
    internal var backgroundReport by mutableStateOf("")
    var steps by mutableIntStateOf(0)
    var recorder by mutableStateOf<Recorder?>(null)
    private var supplement by mutableStateOf<InsertionPoint?>(null)
    internal val inserting get() = supplement != null
    internal val recordingPoint get() = supplement
    internal val pendingTap get() = player?.tapPrompt?.takeIf { paused && !switching && busy.isBlank() &&
        !cancelBatch && !savingDebugEdit && recorder == null && it.script === inProgress && displayId > 0 }

    internal fun decidePendingTap(point:com.konpaku.autoapp.engine.TapPrompt,
                                  choice:com.konpaku.autoapp.engine.TapDecision, display:Int) {
        if (display != displayId || pendingTap !== point || player?.decideTap(point,choice) != true) {
            notice = "暂停位置或虚拟屏已变化，请重新核对"
            return
        }
        togglePause()
    }

    internal val canReviseReceipt get() = player?.receiptPoint?.takeIf { paused && !switching && busy.isBlank() &&
        recorder == null && it.script === inProgress && repairs.baseline(it.script) == it.script }
    internal val canInsert get() = player?.insertionPoint?.takeIf { paused && !switching && busy.isBlank() &&
        recorder == null && it.script === inProgress && repairs.baseline(it.script) == it.script }
    var player by mutableStateOf<Player?>(null)
    var inProgress by mutableStateOf<Script?>(null, referentialEqualityPolicy())
    private var repairs = RepairSession()
    var displayId by mutableIntStateOf(-1)
    var service by mutableStateOf<RunService?>(null)
    private var running: Job? = null
    private var switching = false
    private var surface: Surface? = null
    private var inputEpoch = AtomicInteger()
    val active get() = recorder != null || inProgress != null
    internal val canIdle get() = game != null && !paused && recorder == null && busy.isBlank()
    internal val showingIdle get() = idle.visible(inProgress != null,game != null,recorder != null,paused)
    fun enterIdle() {
        if (canIdle) idle.enter(inProgress != null,game != null,recorder != null,paused)
    }
    val canTouch get() = !switching && busy.isBlank() && (inProgress == null || paused || inserting) && game != null

    override fun onCreate() {
        super.onCreate()
        simpleHome = displayPrefs.getBoolean("simpleHome",true)
        screen = homeScreen
        recoverLibraryImport(store.root)
        link.refresh()
        games = store.games()
        refresh()
    }

    internal fun chooseHome(simple: Boolean) {
        simpleHome = simple
        displayPrefs.edit().putBoolean("simpleHome",simple).apply()
        screen = homeScreen
    }

    fun saveGame(g: Game) {
        games = games.filterNot { it.pkg == g.pkg } + g
        store.saveGames(games)
    }
    fun refresh() {
        scripts = store.scripts()
        last = scripts.associate { it.id to store.lastResult(it) }
        flows = store.flows()
        flowLast = flows.associate { it.id to store.lastFlow(it) }
    }
    fun newFlow(game: Game) {
        val names = flows.filter { it.game.pkg == game.pkg }.map { it.name }.toSet()
        val name = generateSequence(1) { it + 1 }.map { if(it==1) "我的日常" else "日常流程 $it" }
            .first { it !in names }
        openFlow(FlowPlan(game, name))
    }

    fun openFlow(plan: FlowPlan) {
        if (active || busy.isNotBlank()) { notice = "请先结束当前任务"; return }
        returnPage = if(screen in listOf("游戏","托管")) screen else "流程"
        editing = null
        draftFlow = plan
        originalFlow = plan
        addRecordingAsLaunch = null
        screen = "编排流程"
    }

    fun leaveFlow() {
        if (active && recordingForFlow) { screen = "预览"; return }
        if (draftFlow != originalFlow) askDiscard = true else discardFlow()
    }

    fun discardFlow() {
        askDiscard = false
        renameRecorded = null
        draftFlow = null
        originalFlow = null
        addRecordingAsLaunch = null
        screen = returnPage
    }

    fun saveFlow(plan: FlowPlan) {
        if (active || busy.isNotBlank()) return
        val clean = plan.copy(name = plan.name.trim())
        clean.problem(scripts, ledger.dateFor(clean.game))?.let { notice = it; return }
        task("保存流程") {
            withContext(Dispatchers.IO) { store.saveFlow(clean) }
            refresh()
            discardFlow()
            notice = "已保存「${clean.name}」"
        }
    }

    fun deleteFlow(plan: FlowPlan) {
        if (active || busy.isNotBlank()) return
        task("删除流程") {
            withContext(Dispatchers.IO) { store.deleteFlow(plan) }
            refresh()
            if (draftFlow?.id == plan.id) discardFlow()
            notice = "已删除流程，原脚本已保留"
        }
    }

    fun recordPart(plan: FlowPlan, launch: Boolean) {
        if (active || busy.isNotBlank()) return
        task("准备录制") {
            prepare(plan.game)
            draftFlow = plan
            addRecordingAsLaunch = launch
            status = if (launch) "准备好后录制进入主页的操作" else "到达起始画面后点「开始录制」"
            notice = "轻点右侧浮标开始录制，结束时会自动加入流程"
            service?.update()
        }
    }

    fun foldPreview() {
        if (recorder == null) editCapture = null
        screen = when {
            draftFlow != null -> "编排流程"
            editing != null && !active -> "编辑"
            simpleHome && active && runningFlow != null -> "今日"
            else -> "游戏"
        }
        if (recorder == null) addRecordingAsLaunch = null
    }
    fun save(s: Script) { store.save(s); refresh(); editing = s }
    fun saveEdit(s: Script,history: Int = 0, correction: Pair<Step,Step>? = null, onSaved: (() -> Unit)? = null) {
        if (active) return
        task("保存脚本") {
            val old = editing?.takeIf { it.id == s.id }
            if (history != 0) {
                val expected = old?.let { if (history == -1) edits.undo(it) else edits.redo(it) }
                check(expected == s) { "编辑历史已更新" }
            }
            withContext(Dispatchers.IO) {
                store.save(s)
                if (old!=null && history==0 && correction!=null && displayPrefs.getBoolean(REMEMBER_EDITS,true))
                    runCatching { store.learnEdit(s,correction.first,correction.second) }
            }
            if (old != null) edits.record(old,s,history)
            refresh()
            if (editing?.id == s.id) {
                editing = s
                onSaved?.invoke()
            }
        }
    }
    internal fun undoGesture() {
        val draft = recorder ?: return
        if (!inserting && draft.undoLast()) {
            steps=draft.size
            notice="已撤销最后一步，游戏画面未回退"
        } else notice="请松开手指后再撤销"
    }

    internal fun bulk(script: Script, selected: Set<Int>, command: String, at: Int, name: String,
                      delay: Long?, timeout: Long?, threshold: Int? = null, fuzzy:Boolean? = null) {
        if (active || editing != script) return
        task("整理步骤") {
            val revised = withContext(Dispatchers.IO) {
                if (command in setOf("copy","cut","new","extend","group")) clipboard.copy(store,script,selected)
                val updated = when(command) {
                    "copy" -> return@withContext null
                    "cut","delete" -> script.changeSelected(selected) { null }
                    "enable","disable" -> script.changeSelected(selected) { it.copy(enabled = command=="enable") }
                    "time" -> script.changeSelected(selected) {
                        it.bulkSettings(delay,timeout,threshold,fuzzy)
                    }
                    "paste" -> clipboard.paste(store,script,at)
                    "group","new","extend" -> clipboard.paste(store,script,0,name).copy(shared=command=="group")
                    else -> error("未知操作")
                }
                if (updated.steps.none { it.enabled }) {
                    check(command != "extend" && flows.none { it.uses(updated.id) }) { "请保留至少一个启用步骤" }
                } else com.konpaku.autoapp.engine.checkScript(updated,1,null)
                store.save(updated)
                updated
            }
            if (revised == null) {
                notice = "已复制 ${selected.size} 步，可在同一游戏的脚本中粘贴"
                return@task
            }
            if (script.id == revised.id) edits.record(script,revised)
            refresh()
            openEditor(revised)
            notice = "已保存 · 共 ${revised.steps.size} 步"
            if (command == "extend") playPrefix(revised,revised.steps.indexOfLast { it.enabled },true)
        }
    }

    internal fun runUntil(script: Script,index: Int,extend: Boolean) {
        if (active || editing != script) return
        task("准备运行前半段") { playPrefix(script,index,extend) }
    }

    private suspend fun playPrefix(script: Script,index: Int,extend: Boolean) {
        require(index in script.steps.indices && script.steps[index].enabled) { "终点步骤未启用" }
        val prefix = script.copy(steps = script.selection((0..index).toSet()), recovery = Recovery())
        val append = if (extend) EditCapture(script,index+1,0) else null
        launchQueue(listOf(prefix to 1),null,emptyList(),false,script,null,append=append)
    }

    internal fun acceptNotice(script: Script, index: Int, sample: com.konpaku.autoapp.engine.NoticeSample,
                              global: Boolean, done: () -> Unit) {
        if (active || editing != script) return
        task("复核公告响应") {
            val revised = withContext(Dispatchers.IO) {
                com.konpaku.autoapp.engine.NoticeLearning(script,store,vision).accept(index,sample,global)
            }
            if (revised != script) edits.record(script,revised)
            refresh()
            if (editing?.id == script.id) editing = revised
            notice = if (global) "已添加公告响应，可在「主页与弹窗」管理" else "已将关闭公告设为可选步骤"
            done()
        }
    }

    internal fun rememberPage(name: String) {
        val g = game ?: return
        val remote = link.device ?: return
        if (active) return
        task("核对页面标志") {
            val page = withContext(Dispatchers.IO) {
                com.konpaku.autoapp.engine.learnPage(g,name.trim(),store,vision,remote)
            }
            notice = "已记住「${page.name}」的「${page.title}」和「${page.word.text}」"
        }
    }

    internal fun routePages(script: Script, rules: List<PageRule>) {
        if (active || editing != script) return
        task("保存页面分支") {
            val revised = withContext(Dispatchers.IO) { store.applyPageRoutes(script, rules) }
            edits.record(script, revised)
            refresh()
            if (editing?.id == script.id) editing = revised
            notice = "已移动所选步骤并创建页面分支，可撤销"
        }
    }

    internal fun usePage(script: Script, page: SavedPage, index: Int, finish: Boolean) {
        if (active || editing != script) return
        task("应用页面标志") {
            val revised = withContext(Dispatchers.IO) { store.applyPage(script,page,index,finish) }
            edits.record(script,revised)
            refresh()
            if (editing?.id == script.id) editing = revised
            notice = "已应用「${page.name}」，可在历史版本中撤销"
        }
    }

    fun learnHome() {
        val g = game ?: return
        if (active) return
        val remote = link.device ?: return
        task("识别主页") {
            val cfg = withContext(Dispatchers.IO) {
                com.konpaku.autoapp.engine.HomeGuard(g,store,vision).learn(remote)
            }
            notice = "已记录 ${cfg.anchors.size} 个主页标志，可在「主页与弹窗」中查看"
        }
    }
    private suspend fun restart(s: Script) = withContext(Dispatchers.Main) {
        val remote = requireNotNull(link.device)
        val g = s.game
        val newId = withContext(input) {
            remote.preview(null)
            remote.stop()
            remote.start(g.pkg,g.width,g.height,g.dpi)
        }
        if (newId == DISPLAY_BUSY) throw DisplayBusyException()
        check(newId > 0) { "游戏重启失败" }
        displayId = newId
        attach(surface)
    }
    fun openEditor(s: Script) { editing = s; screen = "编辑" }

    internal fun insertPublicSteps(script: Script, source: Script, at: Int) {
        if (active || editing != script) return
        task("插入公共步骤") {
            val updated = withContext(Dispatchers.IO) { store.insertGroup(script, source, at) }
            edits.record(script, updated)
            refresh()
            if (editing?.id == script.id) editing = updated
            notice = "已引用「${source.name}」，可在来源脚本批量更新"
        }
    }

    internal fun refreshLayout(profile:Game, plan:LayoutRefresh?, selection:Set<Int>, undo:List<PublishedTarget>) {
        if (active || preparingAlarm || configuringBatch || game!=profile || displayId<=0 || player!=null) return
        task("核对改版适配") {
            val previous=editing
            val device=checkNotNull(link.device) { "请先进入游戏" }
            val display=displayId
            val count=withContext(Dispatchers.IO) {
                if (plan==null) store.undoPublication(profileAssets(profile),undo)
                else {
                    check(plan.game==profile && installedVersion(profile.pkg)==plan.version) { "游戏版本已改变" }
                    val confirmed=store.scanLayout(profile,plan.version,device,vision,selection.map { plan.changes[it] })
                    plan.requireSameProof(confirmed,selection)
                    check(game==profile && displayId==display && link.device===device &&
                        device.valid(profile.pkg) && !active && player==null) { "游戏窗口已改变" }
                    store.applyLayout(plan,selection,installedVersion(profile.pkg))
                }
            }
            refresh()
            if (previous!=null && previous==editing) editing=scripts.firstOrNull { it.id==previous.id }
            notice=if (plan==null) "已恢复 $count 份脚本的适配前版本"
                else "已适配 $count 份脚本的 ${selection.size} 处定位，仍需实测。可从改版适配撤销"
        }
    }

    internal fun updateTargets(source:Script, plan:TargetPlan?, selection:Set<Int>, undo:List<PublishedTarget>) {
        if (active || editing!=source) return
        task("更新关联目标") {
            val count=withContext(Dispatchers.IO) {
                if (plan==null) store.undoPublication(source,undo)
                else {
                    check(source==plan.owner)
                    store.applyTargets(plan,selection)
                }
            }
            refresh()
            notice=if (plan==null) "已撤销上次目标更新，共 $count 份脚本"
                else "已更新 $count 份脚本的 ${selection.size} 处目标，可在统一目标库撤销"
        }
    }

    internal fun updatePublicSteps(plan: Publication, selection: Set<Int>, detach: Boolean, undo: Boolean) {
        if (active || editing != plan.source) return
        task("整理公共步骤") {
            val count = withContext(Dispatchers.IO) {
                if (undo) store.undoPublication(plan.source) else store.publish(plan, selection, detach)
            }
            refresh()
            notice = when {
                undo -> "已恢复 $count 份脚本，公共步骤组保持不变"
                detach -> "已解除 $count 份脚本中的选定引用，保留当前步骤"
                else -> "已更新 $count 份脚本中的 ${selection.size} 处引用"
            }
        }
    }

    internal fun saveDiagnosticFix(script: Script, record: TaskRecord, fix: com.konpaku.autoapp.ai.CheckedFix) {
        if(active || busy.isNotBlank()) return
        task("重新核验异常现场") {
            val revised=withContext(Dispatchers.IO) { store.confirmDiagnosticFix(script,record,vision,fix) }
            if (editing == script) edits.record(script,revised)
            refresh()
            if(editing?.id==script.id) editing=revised
            notice="已更新第 ${record.step} 步，下次运行生效。可从历史版本撤销"
        }
    }

    internal fun saveVariant(script: Script, record: TaskRecord, crop: com.konpaku.autoapp.ui.Replacement, live: Boolean) {
        val target = player
        val original = inProgress
        val session = repairs
        fun samePause() = target != null && player === target && paused && original === inProgress &&
            original === script && session === repairs && target.failureImage == record.failureImage && target.lastFailure == record.reason
        if (if (live) !samePause() else active) { notice="任务状态已变，请重新核对"; return }
        task("保存备用状态") {
            val baseline = if (live) session.baseline(script) else script
            val updated = withContext(Dispatchers.IO) {
                require(store.scripts().singleOrNull { it.id == script.id } == baseline &&
                    store.file(script,"script.json").lastModified() <= record.startedAt &&
                    Reports.image(store,script,record).isNotBlank()) { "脚本或现场已变更" }
                val revised = baseline.learnState(record.step-1,ImageMarker(crop.name,crop.region,.94f))
                store.snapshot(script,crop.name,crop.bytes)
                store.save(revised)
                revised
            }
            if (live) session.saved(baseline,updated)
            refresh()
            if (editing?.id == updated.id) editing=updated
            if (live && samePause()) {
                target!!.learnForResume(requireNotNull(original),updated)
                togglePause()
                notice="已保存，继续核对当前画面"
            } else notice="备用状态已保存，下次运行生效"
        }
    }

    fun recordEdit(script: Script, index: Int, replaceCount: Int) {
        if (active || busy.isNotBlank()) return
        task("准备局部录制") {
            require(index in 0..script.steps.size && replaceCount in 0..script.steps.size-index)
            prepare(script.game)
            editing = script
            editCapture = EditCapture(script, index, replaceCount)
            notice = "到达起始画面后再点开始录制，结束时将更新「${script.name}」"
            status = if (replaceCount == 0) "插入录制" else "替换第 ${index+1} 步起的 $replaceCount 步"
        }
    }

    fun playFrom(script: Script,index: Int) {
        if (active || busy.isNotBlank() || script.steps.getOrNull(index)?.enabled != true) return
        startQueue(listOf(script.startingAt(index) to 1),null,emptyList(),false,script)
    }

    internal fun resumeVerified(script: Script,index: Int,expectedDisplay: Int) {
        check(!active && busy.isBlank() && expectedDisplay > 0 && expectedDisplay == displayId && game == script.game)
        startQueue(listOf(script.startingAt(index) to 1),null,emptyList(),false,script,expectedDisplay)
    }

    internal fun checkpointSource(script: Script) = repairs.baseline(script)

    internal fun journal() = ProgressJournal(store) { ledger.dateFor(it).toString() }
    internal fun resumeProgress(script: Script, point: VerifiedProgress) {
        if (active || busy.isNotBlank()) return
        val remote = link.device ?: return
        val display = displayId
        task("核对断点与下一步") {
            cancelTouch()
            withContext(input) { /* Drain queued gestures. */ }
            withContext(Dispatchers.IO) {
                check(journal().read(script) == point) { "断点已过期，请重新运行" }
            }
            check(!active && game == script.game && display > 0 && displayId == display && remote === link.device)
            launchQueue(listOf(script to point.rounds),null,emptyList(),false,null,null,
                expectedDisplay = display, resume = point)
        }
    }

    private fun beginService() {
        startForegroundService(Intent(this,RunService::class.java))
    }
    private fun disconnected() {
        idle.dismiss()
        if(game == null && !active) return
        cancelTouch()
        val draft = recorder
        recorder = null
        supplement = null
        editCapture = null
        draft?.pause()
        cancelBatch = true
        player?.disconnected()
        game = null
        surface = null
        displayId = -1
        paused = false
        notice = "Shizuku 服务断开，操作已中止。请重新授权后运行。"
        addRecordingAsLaunch = null
        screen = if (draftFlow != null) "编排流程" else "游戏"
        stopService(Intent(this,RunService::class.java))
        if(draft != null) ui.launch {
            runCatching {
                val partial = draft.finish("中断的录制")
                if (partial.steps.isNotEmpty()) {
                    withContext(Dispatchers.IO) { store.save(partial) }
                    refresh()
                }
            }.onFailure { notice = "设备断开，录制未能完整保存" }
        }
    }

    private fun task(title:String, scheduled:Boolean = false, block:suspend () -> Unit) {
        if (busy.isNotBlank()) return
        ui.launch {
            busy = title
            try { block() }
            catch(e: CancellationException) { throw e }
            catch(e: Throwable) {
                notice = e.message?.take(160) ?: "操作失败"
                if (scheduled) scheduler.report("定时托管未启动",notice)
                if (game == null) stopService(Intent(this@AutoApp, RunService::class.java))
            } finally { busy = "" }
        }
    }

    private suspend fun prepare(g: Game, showPreview: Boolean = true) {
        if (link.access != DeviceLink.Access.READY) {
            if (showPreview) link.request()
            error("请在授权完成后再试")
        }
        if (service == null) beginService()
        val remote = link.connect()
        val reuse = game == g && displayId > 0 && withContext(Dispatchers.IO) {
            remote.valid(g.pkg) && remote.frame()?.isNotEmpty() == true
        }
        if (!reuse) {
            cancelTouch()
            game = null
            displayId = withContext(input) {
                remote.preview(null)
                remote.stop()
                remote.start(g.pkg,g.width,g.height,g.dpi)
            }
            if (displayId == DISPLAY_BUSY) throw DisplayBusyException()
            check(displayId > 0) { "无法在虚拟屏启动游戏，请确认应用可用且未被其他虚拟屏占用" }
        }
        game = g
        status = "游戏预览"
        if (showPreview) screen = "预览"
        attach(surface)
        service?.update()
    }

    fun open(g:Game, record:Boolean = false) {
        if(active) { screen="预览"; return }
        task("正在打开 " + g.name) {
            prepare(g)
            if (record) beginRecording()
        }
    }

    fun attach(s:Surface?) {
        surface = s
        val remote = link.device ?: return
        ui.launch(input) { runCatching { remote.preview(s) } }
    }

    fun touch(action:Int,x:Int,y:Int,id:Int) {
        if(!canTouch) return
        val remote = link.device ?: return
        val epoch = inputEpoch.get()
        val current = recorder
        val retire = action == 0 && inProgress != null && paused && current == null
        if (action == 0 && inProgress != null && (paused || inserting)) player?.manualTouch()
        current?.touch(action,x,y,id)
        if (current != null) steps = current.size
        ui.launch(input) {
            if(epoch != inputEpoch.get()) return@launch
            if (retire && runCatching { journal().invalidate() }.isFailure) {
                withContext(Dispatchers.Main) { notice = "断点无法清除，请先停止脚本" }
                return@launch
            }
            val ok = runCatching { remote.touch(action,x,y,id) }.getOrDefault(false)
            if(!ok && action == 0) withContext(Dispatchers.Main) {
                if (current != null && current === recorder && !paused) togglePause()
                notice = "游戏触控不可用，请检查游戏是否在虚拟屏上"
            }
        }
    }

    fun cancelTouch() {
        inputEpoch.incrementAndGet()
        recorder?.touch(3,0,0,0)
        val remote = link.device ?: return
        ui.launch(input) { runCatching { remote.touch(3,0,0,0) } }
    }

    fun beginRecording() {
        val g = game ?: return
        if (active) return
        startRecorder(g)
    }

    internal fun recordMissing(point: InsertionPoint) {
        if (canInsert !== point) return
        val remote = link.device ?: return
        val display = displayId
        task("准备现场补录") {
            cancelTouch()
            withContext(input) { /* Drain manual input. */ }
            withContext(Dispatchers.IO) {
                check(remote.valid(point.script.game.pkg) && store.scripts().singleOrNull {
                    it.id == point.script.id } == point.script) { "原脚本或虚拟屏已变化" }
                journal().invalidate()
            }
            check(point === player?.insertionPoint && paused && display == displayId &&
                remote === link.device && point.script === inProgress && !cancelBatch) { "暂停已结束" }
            supplement = point
            startRecorder(point.script.game)
        }
    }

    private fun startRecorder(g: Game) {
        val remote = link.device ?: return
        idle.dismiss()
        steps = 0
        paused = false
        status = if (inserting) "补录后请回到原目标。示范关窗时只点一次关闭" else "正在录制"
        lateinit var current: Recorder
        current = Recorder(g,remote,store) { problem ->
            ui.launch {
                if (recorder === current) {
                    paused = true
                    status = problem
                    notice = problem
                    service?.update()
                }
            }
        }
        recorder = current
        current.assist(vision,assistant.options)
        current.start()
        service?.update()
    }

    fun togglePause() {
        if (savingDebugEdit || !active || switching || (player == null && recorder == null)) return
        if (inserting) {
            val r = recorder ?: return
            if (paused) {
                cancelTouch()
                r.resume()
                status = "正在补录"
            } else {
                r.pause()
                status = "补录已暂停"
            }
            paused = !paused
            service?.update()
            return
        }
        val p = player
        val r = recorder
        switching = true
        ui.launch {
            try {
                if (!paused) {
                    idle.dismiss()
                    r?.pause()
                    p?.pause()
                    p?.awaitPaused()
                    if (p !== player || r !== recorder) return@launch
                    paused = true
                    status = if(r != null) "录制已暂停" else "执行已暂停"
                } else {
                    cancelTouch()
                    withContext(input) { /* Drain pending manual touches, including CANCEL. */ }
                    if (p !== player || r !== recorder) return@launch
                    paused = false
                    status = if(r != null) "正在录制" else "继续执行"
                    r?.resume()
                    p?.resume()
                }
                service?.update()
            } finally { switching = false }
        }
    }

    internal fun finishSupplement(
        optional: Boolean, saveOnly: Boolean = false, asNotice: ((LiveNotice) -> Unit)? = null,
        keep: Boolean = true,
    ) {
        val point = supplement ?: return
        val r = recorder ?: return
        val p = player ?: return
        val remote = link.device ?: return
        val display = displayId
        val session = repairs
        fun current() = paused && !cancelBatch && !switching && p === player && point === p.insertionPoint &&
            inProgress === point.script && display > 0 && displayId == display && remote === link.device && session === repairs
        task("核对补录与现场") {
            savingDebugEdit = true
            val source = point.script
            cancelTouch()
            recorder = null
            supplement = null
            paused = true
            status = "原任务仍暂停 · 第 ${point.index+1} 步"
            service?.update()
            try {
                withContext(input) { /* Wait for touch release. */ }
                val raw = r.finish("现场补录 · ${source.name.take(40)}")
                if (asNotice != null) {
                    val draft = withContext(Dispatchers.IO) {
                        try {
                            // Read the original gesture even if an advisor supplied an OCR candidate.
                            check(current() && raw.steps.size == 1) { "仅支持单次关闭示范" }
                            LiveNoticeLearning(point,store,vision).inspect(store.raw(raw) ?: raw,remote)
                        } finally {
                            if (raw.id != source.id) store.delete(raw)
                        }
                    }
                    check(current()) { "暂停位置已变化，未保存规则" }
                    asNotice(draft)
                    return@task
                }
                if (raw.steps.isEmpty()) {
                    status = "未录到操作，原任务仍暂停"
                    return@task
                }
                withContext(Dispatchers.IO) { store.save(raw) }
                status = "补录已独立保存 · 原任务仍暂停"
                if (saveOnly) return@task
                if (!keep) {
                    // The player is still suspended in its original lookup. Nothing has to
                    // be inserted or replayed for a one-off demonstration.
                    withContext(Dispatchers.IO) {
                        verifyNext(point.block,point.address.index,remote,store,vision,manual=true)
                        check(store.scripts().singleOrNull { it.id == source.id } == source && current()) {
                            "原脚本或暂停位置已改变"
                        }
                        store.delete(raw)
                    }
                    check(current()) { "暂停位置已变化" }
                    notice = "已核对当前目标，本轮继续，原脚本未修改"
                } else {
                    val updated = withContext(Dispatchers.IO) {
                        val analyzed = Analyzer(vision, store, assistant.options.mask).analyze(raw,r.iconSamples)
                        point.prepare(analyzed,optional,store,vision,remote)
                    }
                    check(current()) { "暂停位置已变化" }
                    withContext(Dispatchers.IO) {
                        synchronized(store) {
                            check(store.scripts().singleOrNull { it.id == source.id } == source) { "原脚本已变更" }
                            store.save(updated)
                        }
                        runCatching { store.delete(raw) }
                    }
                    session.saved(source, updated)
                    edits.record(source,updated)
                    if (editing?.id == source.id) editing = updated
                    check(current()) { "已保存补录，任务已结束" }
                    p.applyInsertion(point,updated)
                    inProgress = updated
                    notice = "已插入 ${raw.steps.size} 步，本轮不重复刚才的操作"
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (p === player) status = status + " · " + (e.message ?: "补录未能合并")
                throw e
            } finally {
                savingDebugEdit = false
                refresh()
                service?.update()
            }
            togglePause()
        }
    }

    internal fun confirmNotice(demo: LiveNotice, onSaved: () -> Unit) {
        val point = demo.point
        val remote = link.device ?: return
        val display = displayId
        val p = player ?: return
        fun current() = paused && !cancelBatch && !switching && p === player && point === p.insertionPoint &&
            inProgress === point.script && display > 0 && displayId == display && remote === link.device
        if (canInsert !== point || !current()) return
        task("再次核对返回页面") {
            savingDebugEdit = true
            try {
                cancelTouch()
                withContext(input) { /* Wait for all manual touches to finish. */ }
                withContext(Dispatchers.IO) {
                    verifyNext(point.script,point.index,remote,store,vision,previous=demo.sample.action.outcome)
                }
                check(current()) { "暂停位置已变化，未保存规则" }
                withContext(Dispatchers.IO) { demo.save(store) }
                refresh()
                onSaved()
                status = "已记住公告 · 原任务仍暂停，点继续恢复执行"
                notice = "已记住「${demo.sample.title}」，下次启动脚本生效。可在「主页与弹窗」停用或移除。"
            } finally { savingDebugEdit = false }
        }
    }

    fun finishRecording() {
        if (inserting) { finishSupplement(false,true); return }
        val r = recorder ?: return
        val edit = editCapture
        val target = addRecordingAsLaunch
        val draft = draftFlow
        task("保存录制与关键画面") {
            cancelTouch()
            recorder = null
            paused = false
            status = "游戏预览"
            service?.update()
            val title = when (target) {
                true -> "进入主页"
                false -> "新脚本"
                null -> "日常"
            }
            val used = scripts.filter { it.game.pkg == game?.pkg }.map { it.name }.toSet()
            val number = generateSequence(1) { it + 1 }.first { "$title $it" !in used }
            val raw = r.finish("$title $number")
            if (raw.steps.isEmpty()) {
                editCapture = null
                addRecordingAsLaunch = null
                withContext(Dispatchers.IO) { store.delete(raw) }
                notice = "未保留任何操作，已结束本次录制"
                return@task
            }
            withContext(Dispatchers.IO) { store.save(raw) }
            refresh()
            if (edit != null) {
                editCapture = null
                try {
                    busy = "正在合并新录制"
                    val capture = Analyzer(vision, store, assistant.options.mask).analyze(raw, r.iconSamples)
                    val merged = withContext(Dispatchers.IO) {
                        val original = store.scripts().singleOrNull { it.id == edit.script.id }
                        check(original == edit.script) { "原脚本有变动，本次录制已独立保留" }
                        store.splice(edit.script,edit.index,edit.count,capture).also {
                            com.konpaku.autoapp.engine.checkScript(it,1,null)
                            store.save(it)
                            store.delete(raw)
                        }
                    }
                    openEditor(merged)
                    if (assistant.options.review) reviewAfterRecording = merged.id
                    notice = "已更新 ${capture.steps.size} 步，可在历史版本中恢复"
                } finally { refresh() }
                return@task
            }
            if (target != null && draft != null && draft.game.compatibleWith(raw.game)) {
                addRecordingAsLaunch = null
                draftFlow = if (target) draft.copy(launchId = raw.id)
                    else draft.copy(parts = draft.parts + FlowPart(raw.id))
                screen = "编排流程"
                notice = "「${raw.name}」已独立保存，请保存流程以保留新顺序"
                try { analyzeRaw(raw, r.iconSamples) } finally {
                    editing = null
                    renameRecorded = raw.id
                }
            } else {
                recentRecordingId = raw.id
                openEditor(raw)
                try { analyzeRaw(raw, r.iconSamples) } finally {
                    if (assistant.options.review) reviewAfterRecording = raw.id
                }
            }
        }
    }
    internal fun applyRecordingAdvice(source: Script, revised: Script) {
        if (active || busy.isNotBlank()) return
        task("保存录制建议") {
            withContext(Dispatchers.IO) {
                check(store.scripts().singleOrNull { it.id == source.id } == source &&
                    source.copy(steps=revised.steps)==revised) { "脚本已修改，请重新查看建议" }
                val helpers=store.assist(source.game)
                check(helpers.returnId!=source.id && helpers.popups.none { it.scriptId==source.id }) {
                    "此脚本正在处理主页或弹窗，请先在「主页与弹窗」中移除引用"
                }
                com.konpaku.autoapp.engine.checkScript(revised,1,null)
                store.save(revised)
            }
            refresh()
            if (editing?.id==source.id) editing=revised
            notice="已应用录制建议，可从脚本历史中撤销"
        }
    }

    fun reanalyze(s:Script) = task("读取录制数据") {
        analyzeRaw(s)
    }
    fun completeOutcomes(script: Script) = task("正在本地比对点击前后的画面") {
        val updated = Analyzer(vision, store, assistant.options.mask).inferOutcomes(script)
        val added = updated.steps.count { it.outcome != null } - script.steps.count { it.outcome != null }
        if (added > 0) {
            withContext(Dispatchers.IO) { store.save(updated) }
            refresh()
            if (editing?.id == script.id) editing = updated
            notice = "新增 $added 个结果验证，已保留原有编辑"
        } else notice = "没有找到可靠的新标志。可在步骤里看图选字、补拍或框选模板"
    }
    private suspend fun analyzeRaw(raw:Script, samples: com.konpaku.autoapp.recorder.IconSamples? = null) {
        busy = "本地识别按钮和点击结果"
        val local = withContext(Dispatchers.Default) { Analyzer(vision,store,assistant.options.mask).analyze(raw, samples) }
        withContext(Dispatchers.IO) { store.save(local) }
        refresh()
        editing = local
        if(assistant.postEnabled) {
            busy = "DeepSeek 正在整理步骤"
            try {
                val improved = withContext(Dispatchers.IO) { assistant.optimize(local,store,vision) }
                withContext(Dispatchers.IO) { store.save(improved) }
                refresh()
                editing = improved
            } catch(e: Exception) { notice = "AI 分析未完成，已保留本地识别结果" }
        }
    }

    internal var argumentRun by mutableStateOf<com.konpaku.autoapp.ui.ArgumentRun?>(null)

    internal fun playWithArguments(s: Script, count: Int, trial: Int?, arguments: Map<String,String>) {
        if (active || busy.isNotBlank()) return
        try {
            if (s.hasParameters()) check(scripts.singleOrNull { it.id == s.id } == s) { "脚本已变更，请重新运行" }
            val live = s.bindArguments(arguments,"@manual")
            startQueue(listOf(live to if (trial == null) count.coerceIn(1,99) else 1),trial,emptyList(),false)
        } catch (e: Exception) { notice = e.message ?: "请检查脚本参数" }
    }

    fun play(s: Script, count:Int = 1, trial:Int? = null) {
        if (active || busy.isNotBlank()) return
        if (s.hasParameters()) {
            argumentRun = com.konpaku.autoapp.ui.ArgumentRun(s,count,trial)
            return
        }
        startQueue(listOf(s to if (trial == null) count.coerceIn(1,99) else 1), trial, emptyList(), false)
    }

    fun playFlow(plan: FlowPlan) {
        if (active || busy.isNotBlank()) return
        try {
            val run = ledger.forPlan(plan,scripts)
            if (run.items.isEmpty()) { notice = "今天没有启用的脚本，未启动游戏"; return }
            startQueue(run.queue,null,listOf(run),false)
        } catch (e: Exception) { notice=e.message ?: "流程不可用" }
    }

    fun runBatch(runs: List<BatchRun>) {
        if (active || busy.isNotBlank() || runs.isEmpty()) return
        startQueue(runs.first().queue,null,runs,true)
    }

    internal suspend fun previewRecovery(): QueueRecovery = withContext(Dispatchers.IO) {
        ledger.recoverQueue(store.flows(),store.scripts(),{ installedVersion(it) },journal()::read)
    }

    internal fun continueQueue(recovery: QueueRecovery) {
        if (active || busy.isNotBlank() || configuringBatch || preparingAlarm || recovery.blocked) return
        task("核对中断的托管队列") {
            val runs = recovery.runs
            val first = runs.first().items.first().script
            val expected = if (recovery.boundary != null || recovery.restartRound) {
                val point = recovery.boundary
                val display = displayId
                val remote = checkNotNull(link.device) { "请先在预览中定位游戏画面" }
                check(game == first.game && display > 0) { "请先在预览中定位游戏画面" }
                cancelTouch()
                withContext(input) { /* drain the last manual input before reading the display */ }
                withContext(Dispatchers.IO) {
                    if (point != null) point.verify(first,remote,store,vision)
                    else com.konpaku.autoapp.engine.verifyNext(first,0,remote,store,vision,manual=true)
                }
                check(displayId == display && remote === link.device && game == first.game) { "游戏画面已关闭" }
                display
            } else null
            launchQueue(runs.first().queue,null,runs,true,null,null,
                expectedDisplay=expected,resume=recovery.boundary,recovery=recovery)
        }
    }

    /** Explicit, one-shot UI test. No alarm registration, ledger writes or game queue. */
    internal fun testScheduledUnlock() {
        if (!uiResumed || !availableForSchedule || service != null || scheduledPin.state.value != PinState.ENABLED) {
            notice = "请先退出其他任务并确认解锁设置"
            return
        }
        task("正在测试定时解锁") {
            val deadline = android.os.SystemClock.elapsedRealtime() + 60_000L
            preparingAlarm = true
            alarmCancelled = false
            try {
                link.refresh()
                check(link.access == DeviceLink.Access.READY) { "请先启动并授权 Shizuku" }
                val ticket = scheduler.ticket
                check(ticket.rule.mode != ScheduleMode.AUTO ||
                    ticket.due !in System.currentTimeMillis()..(System.currentTimeMillis()+90_000)) {
                    "即将执行定时托管，请稍后测试"
                }
                status = "请按电源键锁屏，20 秒后测试一次"
                beginService()
                val testService = withTimeoutOrNull(4000) {
                    while (service == null) delay(100)
                    service
                } ?: error("测试服务未启动")
                fun valid() = preparingAlarm && !alarmCancelled && !active && game == null &&
                    service === testService && link.access == DeviceLink.Access.READY &&
                    android.os.SystemClock.elapsedRealtime() < deadline
                android.util.Log.i("AutoApp.WakeTest","started")
                repeat(20) {
                    check(valid()) { "测试已取消" }
                    delay(1000)
                }
                check(valid()) { "测试已取消" }
                val lock = getSystemService(android.app.KeyguardManager::class.java)!!
                check(lock.isKeyguardLocked && lock.isDeviceLocked) { "手机未进入安全锁屏，未测试 PIN" }
                android.util.Log.i("AutoApp.WakeTest","locked")
                status = "正在验证定时解锁"
                testService.update()
                unlockForSchedule(test=true,valid=::valid)
                notice = "定时解锁测试成功，未启动游戏"
                android.util.Log.i("AutoApp.WakeTest","verified")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice = if (e is IllegalStateException) e.message.orEmpty() else "测试未通过，请检查设备服务"
                android.util.Log.i("AutoApp.WakeTest","stopped")
            } finally {
                preparingAlarm = false
                status = ""
                stopService(Intent(this@AutoApp,RunService::class.java))
            }
            scheduler.reportUnlockTest(notice)
        }
    }

    internal fun startScheduled(token: String?, caller: RunService, startId: Int) {
        val grant = scheduler.claim(token)
        if (grant == null || !availableForSchedule) {
            if (grant != null) scheduler.report("定时托管已跳过","已有任务或游戏正在运行")
            if (!active && game == null && busy.isBlank()) caller.stopSelfResult(startId)
            return
        }
        task("正在准备定时托管", scheduled = true) {
            preparingAlarm = true
            alarmCancelled = false
            try {
                status = "检查今日未完成任务"
                caller.update()
                val runs = withContext(Dispatchers.IO) { ledger.scheduledQueue(flows,scripts,grant) }
                if (runs.isEmpty()) {
                    scheduler.report("定时托管已检查", if (grant?.branchOnly == true)
                        "原重查未执行，计划已变更、过期或已处理，请查看托管记录"
                        else "当前没有可执行的剩余任务，请在托管页查看完成、暂缓和前置状态")
                    caller.stopSelfResult(startId)
                    return@task
                }
                // The Shizuku binder may arrive after this process was started by Android.
                link.refresh()
                withTimeoutOrNull(4_000L) {
                    while (!alarmCancelled && link.access == DeviceLink.Access.NO_SERVICE) {
                        delay(200L)
                        link.refresh()
                    }
                }
                check(!alarmCancelled && service === caller && scheduler.stillValid(grant)) { "定时任务已取消或过期" }
                check(link.access == DeviceLink.Access.READY) { "请检查 Shizuku 运行状态和授权后手动启动" }
                if (scheduledPin.state.value != PinState.OFF) {
                    status = "正在核对定时解锁条件"
                    caller.update()
                    unlockForSchedule {
                        !alarmCancelled && preparingAlarm && service === caller &&
                            link.access == DeviceLink.Access.READY && scheduler.stillValid(grant)
                    }
                }
                launchQueue(runs.first().queue,null,runs,true,null,grant)
            } finally { preparingAlarm = false }
        }
    }

    private suspend fun releaseGame() {
        cancelTouch()
        game = null
        surface = null
        displayId = -1
        withContext(input) { link.device?.preview(null); link.device?.stop() }
    }

    private fun startQueue(single: List<Pair<Script, Int>>, trial: Int?, runs: List<BatchRun>, managed: Boolean,
                           source: Script? = null, expectedDisplay: Int? = null) {
        if (single.isEmpty()) return
        task(if (managed) "准备托管" else "准备运行") {
            launchQueue(single, trial, runs, managed, source, null, expectedDisplay)
        }
    }

    private suspend fun launchQueue(single: List<Pair<Script, Int>>, trial: Int?, runs: List<BatchRun>,
                                    managed: Boolean, source: Script?, alarm: AlarmTicket?, expectedDisplay: Int? = null,
                                    append: EditCapture? = null, debug: DebugRequest? = null,
                                    resume: VerifiedProgress? = null, recovery: QueueRecovery? = null) {
            if (runs.isNotEmpty() && !managed) ledger.validate(runs, flows, scripts, false)
            val all = if (runs.isEmpty()) single else runs.flatMap { it.queue }
            for ((s, n) in all) {
                s.parameterProblem(s.runtimeArgs)?.let { error(it) }
                com.konpaku.autoapp.engine.checkScript(s,n,trial)
            }
            if (link.access != DeviceLink.Access.READY) {
                if (alarm == null) link.request()
                error("请在授权后再试")
            }
            if (runs.isNotEmpty()) withContext(Dispatchers.IO) {
                if (managed) ledger.beginManaged(runs,store.flows(),store.scripts(),{ installedVersion(it) },recovery,journal()::read)
                else ledger.beginBatch(runs)
            }
            if (alarm == null) beginService()
            else if (alarmCancelled || service == null || !scheduler.stillValid(alarm)) {
                withContext(Dispatchers.IO) { ledger.closePending(runs,"定时任务已取消或过期") }
                error("定时任务已取消或过期")
            }
            cancelBatch = false
            manualStop = false
            paused = false
            repairs = RepairSession(source)
            inProgress = single.first().first
            idle.dismiss()
            val batchPage = if (screen == "今日") "今日" else "托管"
            if (managed && screen in setOf("托管","今日") && displayPrefs.getBoolean(IDLE_AUTO, false)) {
                idle.enter(playing = true, hasGame = game != null, recording = false, paused = false)
            }
            running = ui.launch {
                var autoRecord = false
                var completed = 0
                var assisted = 0
                var conditions = 0
                var failures = 0
                var reviews = 0
                var blocked = 0
                val skippedGames = mutableMapOf<String,String>()
                try {
                    val count = maxOf(1,runs.size)
                    for (n in 0 until count) {
                        if (cancelBatch) break
                        val run = runs.getOrNull(n)
                        if (managed && run != null && run.mode == BatchMode.REMAINING) ledger.checkScheduledDay(run)
                        if (recovery != null && run != null) {
                            val saved = recovery.ticket.plans.single { it.id == run.plan.id }
                            check(installedVersion(run.plan.game.pkg) == saved.gameVersion) {
                                "游戏版本已改变，未启动后续流程"
                            }
                        }
                        val queue = run?.queue ?: single
                        val s = queue.first().first
                        if (s.game.pkg in skippedGames) {
                            blocked += queue.size
                            if (run != null) withContext(Dispatchers.IO) {
                                ledger.closePending(listOf(run),skippedGames.getValue(s.game.pkg))
                            }
                            continue
                        }
                        val prefix = if (managed) "${n+1}/$count · " else ""
                        val resumed = recovery?.pending?.takeIf { n == 0 }
                        val tracker = run?.let { BatchProgress(ledger,it,resumed) }
                        runningFlow = run?.plan
                        inProgress = s
                        status = prefix+"启动 "+s.game.name
                        service?.update()
                        try {
                            if (expectedDisplay == null || n != 0) prepare(s.game, showPreview = !managed)
                            else {
                                check(displayId == expectedDisplay && game == s.game) { "已核对的虚拟屏已关闭" }
                                screen = "预览"
                            }
                            cancelTouch()
                            withContext(input) { /* Drain manual touches before scripted input. */ }
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            if (resumed != null) throw e
                            if (run != null && !cancelBatch) withContext(Dispatchers.IO) {
                                ledger.mark(run,0,TaskState.FAILED,"启动失败 · "+e.message.orEmpty())
                            }
                            if (!managed || run?.skipGameOnError != true || link.device == null || cancelBatch ||
                                link.access != DeviceLink.Access.READY || e is SecurityException || e is DisplayBusyException) throw e
                            withContext(Dispatchers.IO) { ledger.closePending(listOf(run),"本游戏启动失败") }
                            blocked += queue.size - 1
                            skippedGames[s.game.pkg] = "本游戏启动失败"
                            failures++
                            releaseGame()
                            continue
                        }
                        if (cancelBatch) break
                        val result = runGame(queue,trial,tracker,prefix,managed,alarm != null,debug,
                            resume?.takeIf { n == 0 },resumed)
                        if (run == null) {
                            status = result
                            val completedRange = if (debug?.section != null) result == TrialSection.READY
                                else result.startsWith("已完成 1 轮")
                            if (append != null && !cancelBatch && completedRange && game == append.script.game) {
                                val valid = withContext(Dispatchers.IO) { link.device?.valid(s.game.pkg) == true }
                                if (valid && !cancelBatch) {
                                    val saved = scripts.firstOrNull { it.id == append.script.id } ?: append.script
                                    editCapture = append.copy(script = saved)
                                    editing = saved
                                    autoRecord = endpointVerified
                                    if (!autoRecord) status = "终点未核验，请核对画面再点开始录制"
                                } else status = "游戏已离开虚拟屏，未进入续录"
                            }
                            break
                        }
                        val maintenance = result.startsWith("维护跳过")
                        val deferred = tracker?.deferred == true
                        if (maintenance || deferred) {
                            val reason = if (deferred) "本游戏主页入口未出现，未执行后续任务" else "本游戏维护中"
                            skippedGames[s.game.pkg] = reason
                            withContext(Dispatchers.IO) { ledger.closePending(listOf(run),reason) }
                        }
                        val interrupted = result.startsWith("已停止") || result=="脚本已结束"
                        val stats = requireNotNull(tracker)
                        completed += stats.completedTasks
                        assisted += stats.assisted
                        conditions += stats.satisfied
                        failures += stats.failed
                        reviews += stats.review
                        blocked += stats.blocked + stats.skipped + if (maintenance || deferred) queue.size - stats.current - 1 else 0
                        val inactive = run.plan.parts.size - run.plan.todaysParts(run.date).size
                        val summary = if (interrupted || maintenance || deferred) result else
                            stats.summary() + if (inactive > 0) " · 跳过 $inactive 项" else ""
                        withContext(Dispatchers.IO) { store.recordFlow(run.plan,summary,stats.entries) }
                        status = summary
                        if (interrupted) { cancelBatch=true; break }
                        if (managed) {
                            releaseGame()
                            if (screen == "预览") screen = batchPage
                        }
                    }
                    if (managed && !cancelBatch) status = listOfNotNull(
                        "托管结束 · 自动完成 ${completed-assisted-conditions} 项",
                        if (assisted > 0) "人工协助 $assisted 项" else null,
                        if (conditions > 0) "条件已满足 $conditions 项" else null,
                        if (blocked > 0) "跳过 $blocked 项" else null,
                        if (failures > 0) "失败 $failures 项" else null,
                        if (reviews > 0) "待核实 $reviews 项" else null,
                    ).joinToString(" · ")
                    if (cancelBatch && !status.startsWith("已停止") && status != "脚本已结束") status = "已停止"
                } catch (e: Exception) {
                    status = "已停止 · " + (e.message?.take(100) ?: "运行异常")
                } finally {
                    idle.dismiss()
                    if (managed && (game != null || displayId > 0)) {
                        withContext(NonCancellable) {
                            runCatching { releaseGame() }.onFailure { status = "虚拟屏关闭失败，请检查设备服务" }
                        }
                    }
                    if (runs.isNotEmpty()) {
                        val written = withContext(NonCancellable + Dispatchers.IO) {
                            runCatching {
                                ledger.closePending(runs,"队列已结束，此项未开始",
                                    retainQueue = managed && !manualStop && (cancelBatch || status.startsWith("已停止")))
                            }.isSuccess
                        }
                        if (!written) status = "执行报告保存失败，请核对本次结果"
                    }
                    player = null
                    paused = false
                    runningFlow = null
                    inProgress = null
                    repairs = RepairSession()
                    running = null
                    if (autoRecord && !cancelBatch && game != null) {
                        beginRecording()
                        if (recorder != null) status = "终点已核验 · 正在续录"
                    }
                    notice = status
                    if (alarm != null && !manualStop && !cancelBatch) scheduler.scheduleBranches(alarm,runs)
                    if (managed) scheduler.report(if (alarm != null) "定时托管结果" else "托管结果",
                        status, scheduled = alarm != null)
                    refresh()
                    if (game == null) {
                        if (screen == "预览") screen = if(managed) batchPage else "游戏"
                        stopService(Intent(this@AutoApp, RunService::class.java))
                    } else service?.update()
                }
            }
    }

    private data class DebugRequest(val breaks: Set<Int>, val start: Int, val section: TrialSection? = null)

    internal fun trySection(script: Script, section: TrialSection, matchedDisplay: Int?, position: FlowTrial? = null) {
        if (active || busy.isNotBlank()) return
        task("准备区间试跑") {
            if (position == null) check(editing == script && script.runtimeSlot.isEmpty()) { "请从原脚本重新选择区间" }
            else {
                check(!section.append) { "按流程位置试跑不能续录，请改用原脚本" }
                position.checkCurrent(script,flows,scripts)
            }
            section.validate(script)
            if (matchedDisplay != null)
                check(displayId == matchedDisplay && matchedDisplay > 0 && game == script.game) {
                    "匹配时的虚拟屏已关闭，请重新选择起点"
                }
            val append = if (section.append) EditCapture(script, section.last+1, 0) else null
            launchQueue(listOf(script to 1), null, emptyList(), false, null, null,
                expectedDisplay = matchedDisplay, append = append,
                debug = DebugRequest(emptySet(), section.first, section))
        }
    }

    internal fun debug(script: Script, breaks: Set<Int>, start: Int) {
        if (active || editing != script) return
        task("准备调试") {
            launchQueue(listOf(script to 1),null,emptyList(),false,null,null,
                debug = DebugRequest(breaks.toSet(), start))
        }
    }

    private var savingDebugEdit = false

    internal suspend fun applyTemplateCorrection(fix: TemplateCorrection, record: TaskRecord) {
        val p = checkNotNull(player) { "本轮已结束" }
        val session = repairs
        val remote = checkNotNull(link.device) { "连接已断开" }
        val screenId = displayId
        val original = fix.incident.script
        fun current() = paused && !cancelBatch && !switching && player === p && repairs === session &&
            p.templateIncident === fix.incident && inProgress === original && p.lastFailure == record.reason &&
            p.failureImage == record.failureImage && game == original.game && link.device === remote &&
            screenId > 0 && displayId == screenId
        check(!savingDebugEdit && busy.isBlank() && current()) { "暂停位置已变，请重新诊断" }
        val baseline = session.baseline(original)
        savingDebugEdit = true
        busy = "正在核对两张实时画面"
        try {
            cancelTouch()
            withContext(input) { /* Drain manual touches before reading the first live frame. */ }
            withContext(Dispatchers.IO) { fix.verify(remote, store, vision) }
            check(current()) { "暂停位置已改变，未应用修复" }
            withContext(NonCancellable) {
                val saved = withContext(Dispatchers.IO) { fix.save(store, baseline, record) }
                session.saved(baseline, saved)
                if (editing?.id == saved.id) editing = saved
                edits.record(baseline, saved)
                refresh()
                check(current()) { "修复已保存，暂停位置已改变，本轮未继续" }
                p.useCorrection(fix)
                notice = "已修复第 ${record.step} 步，结束后可在脚本历史版本中撤销"
            }
        } finally {
            savingDebugEdit = false
            busy = ""
        }
        togglePause()
    }

    internal suspend fun repairPaused(point: InsertionPoint, step: Step, keep: Boolean) {
        val p = checkNotNull(player)
        val source = point.script
        val session = repairs
        val display = displayId
        val remote = checkNotNull(link.device) { "连接已断开" }
        fun current() = !cancelBatch && !switching && paused && p === player && p.insertionPoint === point &&
            inProgress === source && session === repairs && remote === link.device && display > 0 && displayId == display
        check(!savingDebugEdit && canInsert === point && current()) { "暂停位置已改变" }
        val update = point.retarget(step)
        savingDebugEdit = true
        busy = "正在用两帧现场画面试识别"
        try {
            cancelTouch()
            withContext(input) { /* Drain preview gestures before sampling. */ }
            withContext(Dispatchers.IO) { point.verifyEdit(update,remote,store,vision) }
            check(current()) { "现场已变化，请重新核对" }
            withContext(NonCancellable + Dispatchers.IO) {
                synchronized(store) {
                    check(store.scripts().singleOrNull { it.id==source.id } == source) { "原脚本已改变" }
                    if (keep) store.save(update)
                }
            }
            session.saved(source,if (keep) update else source)
            if (keep) {
                edits.record(source,update)
                if (editing?.id == source.id) editing = update
                refresh()
            }
            check(current()) { "暂停位置变化，已取消续跑" }
            p.useRepairedTarget(point,update,keep)
            if (keep) inProgress = update
        } finally {
            busy = ""
            savingDebugEdit = false
        }
        togglePause()
    }

    internal suspend fun repairReceipt(point: ReceiptPoint, result: Outcome, keep: Boolean) {
        val p = checkNotNull(player)
        val session = repairs
        val source = point.script
        val remote = checkNotNull(link.device) { "设备已断开" }
        val display = displayId
        fun active() = !cancelBatch && !switching && paused && p === player && p.receiptPoint === point &&
            inProgress === source && session === repairs && remote === link.device && display > 0 && displayId == display
        check(!savingDebugEdit && canReviseReceipt === point && active()) { "暂停位置已改变" }
        val update = point.withMarker(result)
        savingDebugEdit = true
        busy = "检查完成条件，不会再次点击"
        try {
            cancelTouch()
            withContext(input) { /* Await queued preview touches. */ }
            withContext(Dispatchers.IO) { point.verify(result,remote,store,vision) }
            check(active()) { "现场已变化，请重新核对" }
            withContext(NonCancellable + Dispatchers.IO) {
                synchronized(store) {
                    check(store.scripts().singleOrNull { it.id == source.id } == source && active()) { "脚本或设备已变化" }
                    if (keep) store.save(update)
                }
            }
            if (keep) {
                session.saved(source,update)
                edits.record(source,update)
                if (editing?.id == source.id) editing = update
                refresh()
            }
            check(active()) { "暂停位置已变化，未继续执行" }
            p.reviseReceipt(point,result,update.takeIf { keep })
            if (keep) inProgress = update
        } finally {
            busy = ""
            savingDebugEdit = false
        }
        togglePause()
    }

    internal suspend fun repairDebug(point: DebugPoint, step: Step) {
        val p = requireNotNull(player) { "调试已结束" }
        fun activePoint() = paused && !cancelBatch && !switching && player === p &&
            p.debugPoint === point && inProgress == point.script
        check(!savingDebugEdit && activePoint()) { "暂停位置已改变" }
        val candidate = p.validateDebugEdit(point,step)
        savingDebugEdit = true
        try {
            withContext(Dispatchers.IO) {
                check(store.scripts().singleOrNull { it.id == candidate.id } == point.script) { "脚本已有更新，请重新调试" }
            }
            check(activePoint()) { "暂停位置已改变" }
            withContext(NonCancellable + Dispatchers.IO) { store.save(candidate) }
            if (editing?.id == candidate.id) editing = candidate
            edits.record(point.script,candidate)
            refresh()
            check(activePoint()) { "已保存，调试位置已改变，本次不会重试" }
            p.replaceDebugTarget(point,candidate)
            inProgress = candidate
        } finally { savingDebugEdit = false }
        togglePause()
    }

    private var endpointVerified = false
    private suspend fun runGame(
        queue: List<Pair<Script,Int>>, trial: Int?, tracker: BatchProgress?, prefix: String, managed: Boolean,
        scheduled: Boolean, debug: DebugRequest?, resume: VerifiedProgress?, resumed: TaskRecord? = null
    ): String {
        var rounds = queue.first().second
        var position = prefix
        val run = tracker?.run
        lateinit var p: Player
        p = Player(requireNotNull(link.device),vision,store,
            versionFor = { pkg -> installedVersion(pkg) },
            adaptIcons = assistant.options.mask && assistant.options.adaptIcons,
            onProgress = { round,step,name ->
            tracker?.step(step)
            ui.launch {
                val text = if (rounds>1 || run == null) "第 $round/$rounds 轮 · " else ""
                if (!paused) status = "$position$text$step $name"
                service?.update()
            }
        }, onPause = { reason -> ui.launch {
            idle.dismiss()
            paused=true
            status="已暂停 · $position$reason"
            if (managed) scheduler.report("托管暂停，请核实",status,scheduled)
            service?.update()
        } }, relaunch = { restart(it) }, skipMaintenance = managed && run?.skipGameOnError == true,
            shouldRun = { i ->
                if (managed && run != null && run.mode == BatchMode.REMAINING) ledger.checkScheduledDay(run)
                val eligible = tracker?.mayBegin(i) != false
                check(eligible || resumed == null || i != 0) { "中断项的前置任务未完成，已阻止续跑" }
                eligible
            },
            onResult = { i,ok,reason,step,image,acted ->
                tracker?.end(i,ok,reason,step,image,acted || (resumed != null && i == 0),p.skippedByRule,p.batchGuard.assisted,
                    p.batchGuard.explicitCondition,p.optionalSteps,p.branchReport)
            })
        p.batchGuard.managed = managed
        if (managed && tracker != null) {
            p.onVerifiedRound = { round -> ledger.verifiedRound(tracker.run,tracker.current,round) }
            if (resumed != null && resume == null) p.reviewedRounds=resumed.completedRounds
        }
        p.autoRepair = displayPrefs.getBoolean(com.konpaku.autoapp.engine.AUTO_REPAIR,false)
        p.autoOptimize = displayPrefs.getBoolean(com.konpaku.autoapp.engine.AUTO_OPTIMIZE_ICONS,false)
        p.autoOffset = displayPrefs.getBoolean(com.konpaku.autoapp.engine.AUTO_OFFSET,false)
        if (managed && run != null) {
            p.batchGuard.currentGameDay = { ledger.dateFor(run.plan.game) == run.date }
        }
        p.batchGuard.allowHomeMiss = managed && run?.deferFromHome == true
        queue.forEach { (script,_) ->
            val saved = repairs.baseline(script)
            if (script !== saved) p.learnForResume(script,saved)
        }
        val plans = flows.toList()
        p.trackProgress({ ledger.dateFor(it).toString() }, resume) { script, point ->
            val record = checkNotNull(if (resumed == null) point.queueRecord(script, ledger.snapshot.value, plans)
                else resumed.takeIf {
                    run != null && resume == point && ledger.snapshot.value.record(run.plan,run.date,run.items.first().part,run.items.first().script) == it
                }) {
                "该托管任务已核实或流程已改变，请检查当前进度"
            }
            // Use the same single-use token as the report's recovery action.
            store.claimResume(script,record)
        }
        player=p
        var result = "意外中断"
        try {
            result = if (debug != null) p.playDebug(queue.single().first,debug.breaks,debug.start,debug.section)
                else if (tracker == null) p.play(queue.first().first,rounds,trial) else
                p.playQueue(queue) { i,script,repeatCount ->
                    tracker.begin(i,script,repeatCount)
                    if (resume==null && p.reviewedRounds==0) {
                        val tracked=tracker.run
                        p.reviewedRounds=ledger.snapshot.value.record(tracked.plan,tracked.date,
                            tracked.items[i].part,tracked.items[i].script)?.completedRounds ?: 0
                    }
                    val live = p.scheduledVersion(script)
                    ui.launch {
                        position = prefix+"${i+1}/${queue.size} ${script.name} · "
                        rounds = repeatCount
                        inProgress=live
                    }
                }
            return result
        } finally {
            endpointVerified = p.endpointVerified
            player=null
            if (tracker != null) withContext(NonCancellable+Dispatchers.IO) {
                val safe = !(resumed != null && tracker.current == 0) &&
                    !p.acted && !p.batchGuard.manualInput && !p.batchGuard.attemptedInput &&
                    !cancelBatch && p.lastFailure.isNotBlank()
                tracker.interrupted(p.lastFailure.ifBlank { result },p.failureImage,safe,p.batchGuard.deferred)
            }
        }
    }

    fun stopAction() {
        manualStop = true
        if (preparingAlarm && !active) { alarmCancelled = true; return }
        idle.dismiss()
        if (recorder != null) {
            val supplementing = inserting
            finishRecording()
            if (!supplementing) return
        }
        cancelBatch = true
        player?.stop()
        cancelTouch()
    }
    fun closeGame() {
        idle.dismiss()
        if(active) { stopAction(); return }
        task("结束虚拟屏") {
            editCapture = null
            cancelTouch()
            game = null
            addRecordingAsLaunch = null
            screen = if(draftFlow != null) "编排流程" else "游戏"
            displayId = -1
            withContext(input) {
                runCatching { link.device?.preview(null); link.device?.stop() }
            }
            stopService(Intent(this@AutoApp,RunService::class.java))
        }
    }
}
