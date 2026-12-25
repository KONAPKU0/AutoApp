package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import com.konpaku.autoapp.data.executionKey
import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.BranchAction
import com.konpaku.autoapp.data.BranchReport
import com.konpaku.autoapp.data.exitAfter
import com.konpaku.autoapp.data.ClickMode
import com.konpaku.autoapp.data.ReceiptTimeout
import com.konpaku.autoapp.data.IncidentPhase
import com.konpaku.autoapp.data.IncidentTimeline
import com.konpaku.autoapp.data.Region
import com.konpaku.autoapp.ai.Suggestions
import com.konpaku.autoapp.data.Outcome
import com.konpaku.autoapp.data.Point
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step
import com.konpaku.autoapp.data.StepAddress
import com.konpaku.autoapp.data.Store
import com.konpaku.autoapp.data.FailureMode
import com.konpaku.autoapp.data.TimeoutAction
import com.konpaku.autoapp.data.GameAssist
import com.konpaku.autoapp.data.PopupKind
import com.konpaku.autoapp.data.PopupRule
import com.konpaku.autoapp.data.compatibleWith
import com.konpaku.autoapp.data.Enhancement
import com.konpaku.autoapp.data.rememberIcon
import com.konpaku.autoapp.data.AttemptResult
import com.konpaku.autoapp.data.Stability
import com.konpaku.autoapp.device.IGameDevice
import com.konpaku.autoapp.device.FrameStamp
import com.konpaku.autoapp.device.sample
import com.konpaku.autoapp.vision.Label
import com.konpaku.autoapp.vision.Vision
import com.konpaku.autoapp.ObservationPace
import com.konpaku.autoapp.vision.LineCache
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import com.konpaku.autoapp.engine.PlaybackGate.State
import kotlinx.coroutines.withContext

/** A player owns one run. A paused run keeps its exact loop and step position in the coroutine. */
class Player(
    private val device: IGameDevice,
    private val vision: Vision,
    private val store: Store,
    private val onProgress: (round: Int, step: Int, name: String) -> Unit = { _, _, _ -> },
    private val onPause: (String) -> Unit = {},
    private val relaunch: (suspend (Script) -> Unit)? = null,
    private val skipMaintenance: Boolean = false,
    private val shouldRun: (Int) -> Boolean = { true },
    private val adaptIcons: Boolean = true,
    private val versionFor: ((String) -> Long)? = null,
    private val onResult: (segment: Int, verified: Boolean, failure: String, step: Int, file: String, acted: Boolean) -> Unit =
        { _, _, _, _, _, _ -> },
) {
    private class Miss(message: String, val absent: Boolean = false) : Exception(message)
    private class GameLeftScreen : IllegalStateException("游戏不在目标虚拟屏上，请检查 Shizuku 和游戏状态")
    private class SkipSteps(val additional: Int, val afterInput: Boolean = false) : Exception()
    private var currentBook: Pair<Script,Stability>? = null
    private fun book(script: Script, step: Step): Stability? {
        val version = versionFor ?: return null
        if (debugging || trialRun || auxiliary ||
            step.kind in setOf(Kind.LOOP,Kind.IF,Kind.STOP)) return null
        currentBook?.takeIf { it.first === script }?.let { return it.second }
        return runCatching { Stability(store,script,version(script.game.pkg)) }
            .getOrNull()?.also { currentBook = script to it }
    }

    private class ExitBranch(val report: BranchReport) : Exception()
    internal var branchReport: BranchReport? = null
        private set
    private class SkipScript(val reason: String, val viaHome: Boolean) : Exception()
    internal var skippedByRule = false
        private set
    private var skippedSteps = 0
    internal val batchGuard = BatchGuard()
    internal val optionalSteps get() = skippedSteps
    internal fun manualTouch() {
        batchGuard.assisted = true
        batchGuard.manualInput = true
    }
    private var matchedAnyTarget = false
    private class Recover(val mode: FailureMode, val reason: String) : Exception()
    private lateinit var assist: GameAssist
    private lateinit var home: HomeGuard
    private var helpers = emptyMap<String,Script>()
    private var auxiliary = false
    private var trialRun = false
    private val popupBudget = PopupBudget()
    private var activePopup: PopupRule? = null
    private var attempt = 0
    // A delayed branch restarts the round. Do not replay a submitted prefix on a wake.
    private var submittedInRound = false
    private var risky = false
    private var confirmed = false
    private var unverifiedAction = false
    private var routeUsed = false
    private var missingReceipt = false
    internal val endpointVerified get() = confirmed && !unverifiedAction
    @Volatile private var debug: DebugRun? = null
    // Rehearse configured click/timeout behaviour without writing the ledger, learning or relaunching.
    private val realSection get() = debug?.section?.real == true
    private val useClickPolicy get() = !debugging || realSection
    internal val debugging get() = debug != null
    internal val debugPoint get() = if (gate.state == State.PAUSED) debug?.point else null
    private class DebugChange(val command: DebugRun.Command) : Exception()
    private var currentStep = 0
    private var currentRound = 0
    internal var onVerifiedRound: ((Int)->Unit)? = null
    internal var reviewedRounds = 0
    private var totalRounds = 1
    private var queued = false
    private var journal: ProgressJournal? = null
    private var resumeBoundary: VerifiedProgress? = null
    @Volatile private var connectionLost = false
    private val revised = mutableMapOf<String, Script>()
    internal fun scheduledVersion(script: Script) = revised[script.executionKey] ?: script
    private class ResumeInsertion(val script: Script, val index: Int) : Exception()
    @Volatile private var insertion: InsertionPoint? = null
    @Volatile private var inserted: ResumeInsertion? = null
    private class ChildEdit(
        val point: InsertionPoint, val update: Script, val resume: StepAddress = point.address,
        val currentOnly: Boolean = false,
    ) : Exception()
    private class ReceiptEdit(val point: ReceiptPoint, val result: Outcome, val update: Script?)
    @Volatile private var receipt: ReceiptPoint? = null
    @Volatile private var receiptEdit: ReceiptEdit? = null
    @Volatile private var prompt: TapPrompt? = null
    @Volatile private var decision: Pair<TapPrompt,TapDecision>? = null
    internal val tapPrompt get() = prompt?.takeIf { gate.state == State.PAUSED && !debugging }

    @Synchronized internal fun decideTap(point:TapPrompt, action:TapDecision): Boolean {
        if (tapPrompt !== point || !point.allows(action) || decision != null || receiptEdit != null || reached != null)
            return false
        decision = point to action
        prompt = null
        receipt = null
        pausedPoint = null
        return true
    }

    internal val receiptPoint get() = receipt?.takeIf { gate.state == State.PAUSED && !debugging }

    internal fun reviseReceipt(point: ReceiptPoint, result: Outcome, saved: Script?) {
        check(receiptPoint === point && !trialRun && !auxiliary &&
            (saved == null || saved == point.withMarker(result))) { "暂停位置或结果已改变" }
        prompt = null
        receiptEdit = ReceiptEdit(point,result,saved)
        receipt = null
        pausedPoint = null
    }

    private fun adoptRevision(old: Script, update: Script, address: StepAddress, resume: StepAddress = address) {
        childTargets.getOrPut(old.executionKey) { java.util.IdentityHashMap() }.bindRevision(old,update,address,resume)
        revised[old.executionKey] = update
        journal?.invalidate()
        lines.clear()
    }
    @Volatile private var childEdit:ChildEdit? = null
    private val childTargets = mutableMapOf<String,java.util.IdentityHashMap<Step,Step>>()

    private fun currentChild(script: Script, original:Step):Step {
        val edits=childTargets[script.executionKey] ?: return original
        var target=original
        while (true) target=edits[target] ?: return target
    }
    internal val insertionPoint get() = insertion?.takeIf { gate.state == State.PAUSED && !debugging }
    internal fun useRepairedTarget(point: InsertionPoint, update: Script, keep: Boolean = true) {
        check(insertionPoint === point && !trialRun && !auxiliary && update == point.retarget(point.address.step(update))) {
            "目标位置或脚本已改变"
        }
        if (point.nested || !keep) childEdit=ChildEdit(point,update,currentOnly = !keep)
        else inserted = ResumeInsertion(update,point.index)
        insertion = null
        missedTemplate = null
        pausedPoint = null
    }

    private var claimQueuePoint: ((Script, VerifiedProgress) -> Unit)? = null
    internal fun trackProgress(day: (com.konpaku.autoapp.data.Game) -> String, boundary: VerifiedProgress? = null,
                               claim: ((Script, VerifiedProgress) -> Unit)? = null) {
        claimQueuePoint = claim
        journal = ProgressJournal(store,day)
        resumeBoundary = boundary
    }

    internal fun disconnected() {
        connectionLost = true
        stop()
    }

    /** Resume at the original target, never by replaying the manual demonstration. */
    internal fun applyInsertion(point: InsertionPoint, update: Script) {
        check(insertionPoint === point && !trialRun && !auxiliary) { "原脚本或暂停位置已改变" }
        val resume = point.afterInsertion(update)
        checkScript(update,totalRounds,null)
        if (point.nested) childEdit = ChildEdit(point,update,resume)
        else inserted = ResumeInsertion(update,resume.index)
        insertion = null
        missedTemplate = null
        pausedPoint = null
    }
    var failureImage = ""
        private set
    var acted = false
        private set
    var lastFailure = ""
        private set
    private class Finished(val status: String) : Exception()
    private class Interrupted : Exception()
    private val gate = PlaybackGate()
    @Volatile internal var pausedPoint: ResumePoint? = null
        private set
    @Volatile private var missedTemplate: TemplateIncident? = null
    internal var autoRepair = false
    internal var autoOptimize = false
    private val checkedSamples = mutableSetOf<Pair<String,Int>>()
    internal var autoOffset = false
    private var offsetUsed = false
    @Volatile private var corrected: Map<Step, TemplateCorrection> = emptyMap()
    internal val templateIncident get() = missedTemplate?.takeIf { !debugging && gate.state == State.PAUSED }
    internal fun useCorrection(fix: TemplateCorrection) {
        check(templateIncident === fix.incident) { "暂停位置已改变" }
        val previous = corrected
        corrected = java.util.IdentityHashMap<Step, TemplateCorrection>().apply {
            putAll(previous)
            put(fix.incident.step, fix)
        }
        missedTemplate = null
    }
    @Volatile private var reached: ResumePoint? = null
    internal fun confirmPoint(point: ResumePoint) {
        check(!debugging && gate.state == State.PAUSED && pausedPoint === point) { "暂停位置已改变" }
        if (point.mode == ResumePoint.Mode.ARRIVED) reached = point
    }
    // A live repair changes read-only observations only, never the current gesture or branch actions.
    @Volatile private var learned: Map<Step, List<com.konpaku.autoapp.data.ImageMarker>> = emptyMap()
    internal fun learnForResume(original: Script, updated: Script) {
        check(!debugging) { "调试中请使用修复当前目标" }
        val entries = java.util.IdentityHashMap<Step,List<com.konpaku.autoapp.data.ImageMarker>>()
        entries.putAll(learned)
        fun visit(a: Step,b: Step) {
            if (a.acceptsVariant() && b.variants != a.variants) entries[a] = b.variants
            a.yes.zip(b.yes).forEach { (x,y) -> visit(x,y) }
            a.no.zip(b.no).forEach { (x,y) -> visit(x,y) }
        }
        original.steps.zip(updated.steps).forEach { (a,b) -> visit(a,b) }
        learned = entries
    }
    private fun observation(step: Step) = learned[step]?.let { step.copy(variants = it) } ?: step
    private var lastFrame: ByteArray? = null
    @Volatile internal var framesRead = 0L
        private set
    @Volatile internal var revisions = 0L
        private set
    private val timeline = IncidentTimeline()

    private fun noteFrame(script:Script, labels:List<Label>, region:Region?, loading:Boolean, verifying:Boolean) {
        if (skipMaintenance && Safety.maintenanceOnly(labels.map { it.text })) throw ManualScreen(maintenance = true)
        if (Suggestions.privateScreen(labels.map { it.text })) lastFrame = null
        if (auxiliary || !script.recovery.keepFailure || lastFrame == null) {
            timeline.clear()
            return
        }
        val phase=when {
            loading -> IncidentPhase.LOADING
            verifying -> IncidentPhase.VERIFY
            else -> IncidentPhase.LOOKUP
        }
        timeline.observe(SystemClock.uptimeMillis(),currentStep,phase,region,lastFrame)
    }
    private val lines = LineCache()
    private val trace = ArrayDeque<String>()
    private fun event(kind:String, detail:String, round:Int=currentRound, index:Int=currentStep) {
        if (trace.size >= 160) trace.removeFirst()
        val line = detail.lineSequence().firstOrNull().orEmpty().take(160).replace('\t',' ')
        trace.addLast("${System.currentTimeMillis()}\t$round\t$index\t$kind\t$line")
    }
    private var budget: PlaybackBudget? = null

    fun stop() = gate.stop()
    fun pause() = gate.pause()
    suspend fun awaitPaused() = gate.awaitPaused()
    @Synchronized fun resume() {
        if (gate.state == State.PAUSED && lastFailure.isNotBlank()) batchGuard.assisted = true
        if (gate.state == State.PAUSED) debug?.resume()
        gate.resume()
    }

    private fun pausedDebug(): DebugRun {
        check(gate.state == State.PAUSED) { "请先暂停调试" }
        return checkNotNull(debug) { "调试已结束" }
    }
    @Synchronized internal fun debugSingle(point: DebugPoint) = pausedDebug().stepOnce(point)
    @Synchronized internal fun debugSkip(point: DebugPoint) = pausedDebug().skip(point)
    @Synchronized internal fun validateDebugEdit(point: DebugPoint, edited: Step): Script =
        pausedDebug().validateEdit(point,edited)
    @Synchronized internal fun replaceDebugTarget(point: DebugPoint, candidate: Script) =
        pausedDebug().replace(point,candidate)

    internal suspend fun playDebug(
        script: Script, breakpoints: Set<Int>, start: Int = script.steps.indexOfFirst { it.enabled },
        section: TrialSection? = null,
    ): String = runSegments(listOf(script to 1),null,null,DebugRun(script,breakpoints,start,section))

    suspend fun play(script: Script, rounds: Int = 1, trial: Int? = null): String =
        runSegments(listOf(script to rounds), trial, null)

    /** One queue owns one gate. Only the asset directory and the local step/round counters change. */
    suspend fun playQueue(
        queue: List<Pair<Script, Int>>,
        onSegment: (index: Int, script: Script, repeatCount: Int) -> Unit = { _, _, _ -> },
    ): String = runSegments(queue.toList(), null, onSegment)

    private val occupied = java.util.concurrent.atomic.AtomicBoolean(false)
    private suspend fun runSegments(
        queue: List<Pair<Script, Int>>,
        trial: Int?,
        onSegment: ((Int, Script, Int) -> Unit)?,
        run: DebugRun? = null
    ): String {
        check(occupied.compareAndSet(false,true)) { "脚本正在运行" }
        pausedPoint = null
        reached = null
        if (run != null) learned = emptyMap()
        debug = run
        return try { runOnWorker(queue,trial,onSegment) }
        finally {
            debug = null
            prompt = null
            decision = null
            occupied.set(false)
        }
    }

    private suspend fun runOnWorker(
        queue: List<Pair<Script, Int>>,
        trial: Int?,
        onSegment: ((Int, Script, Int) -> Unit)?,
    ): String = withContext(Dispatchers.IO) {
        // Validate the entire selection before even the launch script can send a tap.
        require(queue.isNotEmpty()) { "没有可执行的分段" }
        val game = queue.first().first.game
        val profile = store.assist(game)
        assist = profile
        home = HomeGuard(game,store,vision)
        trialRun = trial != null || debugging
        helpers = if (assist.returnId.isNotEmpty() || assist.popups.isNotEmpty())
            store.scripts().filter { it.game.compatibleWith(game) && it.canAssist() }.associateBy { it.id }
        else emptyMap()
        for ((script, rounds) in queue) {
            checkScript(script, rounds, trial)
            val target = script.game
            require(target.pkg == game.pkg && target.width == game.width &&
                target.height == game.height && target.dpi == game.dpi) {
                "分段「${script.name}」的游戏或画面配置不一致"
            }
        }
        var failed = 0
        var blocked = 0
        var skipped = 0
        var skippedActions = 0
        gate.begin()
        try {
            val bookmark = resumeBoundary
            if (bookmark == null) journal?.invalidate() else {
                val script = queue.first().first
                check(!trialRun && queue.first().second == bookmark.rounds &&
                    (if (onSegment == null) queue.size == 1 else bookmark.fromQueue && batchGuard.managed))
                bookmark.verify(script,device,store,vision)
                checkRunning()
                if (bookmark.fromQueue) checkNotNull(claimQueuePoint)(script,bookmark)
                checkNotNull(journal).consume(script,bookmark)
            }
            queue.forEachIndexed { index, (scheduled, rounds) ->
                if (index > 0) {
                    resumeBoundary = null
                    reviewedRounds = 0
                }
                val script = revised[scheduled.executionKey] ?: scheduled
                budget = null
                awaitRunning()
                if (onSegment != null && !shouldRun(index)) {
                    blocked++
                    return@forEachIndexed
                }
                assist = profile.forRoute(script.id)
                batchGuard.reset()
                trace.clear()
                if (resumeBoundary!=null) event("RESUME","从断点继续",bookmark?.round ?: 1,0)
                timeline.clear()
                branchReport = null
                skippedByRule = false
                skippedSteps = 0
                matchedAnyTarget = false
                lastFrame = null
                lastFailure = ""
                failureImage = ""
                // A resumed prefix may already have dispatched input. Never treat a
                // subsequent lookup failure as proof that the whole slot was untouched.
                acted = index == 0 && (bookmark != null || reviewedRounds>0) && onSegment != null
                if (reviewedRounds>0) {
                    check(onSegment!=null && batchGuard.managed && bookmark==null && reviewedRounds<rounds)
                    batchGuard.assisted=true
                    verifyNext(script,0,device,store,vision,manual=true)
                }
                risky = false
                confirmed = false
                unverifiedAction = false
                routeUsed = false
                offsetUsed = false
                missingReceipt = false
                attempt = 0
                currentStep = 0
                currentRound = 1
                popupBudget.reset()
                lines.clear()
                val matcher = FrameMatcher(script, store, vision, lines, scripted = true)
                onSegment?.invoke(index, scheduled, rounds)
                totalRounds = rounds
                queued = onSegment != null || bookmark?.fromQueue == true
                budget = script.recovery.maxMinutes.takeIf { it > 0 }?.let {
                    PlaybackBudget(it, SystemClock.elapsedRealtime())
                }
                if (trial != null) {
                    try {
                        execute(script, matcher, script.steps[trial], 1, trial + 1, script.steps.getOrNull(trial + 1))
                    } catch (signal: ExitBranch) { return@withContext signal.report.reason }
                    checkBudget()
                    return@withContext "单步完成"
                }
                try {
                    val ok = runScript(script,matcher,rounds,onSegment != null)
                    journal?.invalidate()
                    awaitRunning()
                    debug?.let { run ->
                        run.section?.let { section ->
                            val reached = ok && run.skipped == 0 && run.completedRoot == section.last &&
                                (!section.real || !section.append || (confirmed && !unverifiedAction))
                            if (!reached) return@withContext "区间结束 · 未完整到达终点，未续录"
                            if (!section.append) {
                                release()
                                if (gate.acknowledged(State.RUNNING))
                                    onPause("区间到达第 $currentStep 步末尾 · 继续即结束，不执行后续步骤")
                                awaitRunning()
                            }
                            return@withContext TrialSection.READY
                        }
                        return@withContext if (run.skipped == 0) "调试结束" else "调试结束 · 已手动跳过 ${run.skipped} 步"
                    }
                    skippedActions += skippedSteps
                    if (skippedByRule) skipped++ else if (!ok) failed++
                    val verified = ok && confirmed && !unverifiedAction
                    val problem = if (ok) "" else lastFailure
                    val touched = acted || batchGuard.manualInput || (!verified && batchGuard.attemptedInput)
                    onResult(index,verified,problem,currentStep,failureImage,touched)
                    if (branchReport == null && batchGuard.requiresReview(verified,touched,skippedByRule,problem))
                        throw Finished("已停止 · 结果未确认，请在托管页核实后继续")
                    record(script, branchReport?.reason ?: if (ok) "已完成 $rounds 轮" + skipSummary(skippedSteps) else "已跳过 · $lastFailure",
                        verified && skippedSteps==0 && !batchGuard.manualInput && !skippedByRule && resumeBoundary==null)
                } catch (done: Finished) {
                    if (!debugging) record(script, done.status)
                    throw done
                }
            }
            val status = when {
                onSegment == null && branchReport != null -> requireNotNull(branchReport).reason
                skipped > 0 -> "已完成 ${queue.size-failed-blocked-skipped} 项 · 跳过 $skipped 项" +
                    (if (failed > 0) " · 失败跳过 $failed 项" else "") +
                    (if (blocked > 0) " · 前置未通过 $blocked 项" else "")
                blocked > 0 -> "已完成 ${queue.size-failed-blocked} 项 · 失败跳过 $failed 项 · 前置未通过 $blocked 项"
                failed > 0 -> "已完成 ${queue.size-failed} 项 · 失败跳过 $failed 项"
                onSegment == null -> "已完成 ${queue.single().second} 轮"
                else -> "已完成 ${queue.size} 段"
            }
            status + skipSummary(skippedActions)
        } catch (done: Finished) {
            if (!connectionLost) runCatching { journal?.invalidate() }
            done.status
        } finally {
            release()
            if (!connectionLost && gate.state == State.STOPPED) runCatching { journal?.invalidate() }
            insertion = null
            inserted = null
            resumeBoundary = null
            reviewedRounds = 0
            revised.clear()
            receipt = null
            receiptEdit = null
            childTargets.clear()
            childEdit=null
            timeline.clear()
            lastFrame = null
            budget = null
            gate.end()
            lines.clear()
            vision.releaseWorkBuffers()
        }
    }

    private fun skipSummary(count: Int) = if (count > 0) " · 跳过 $count 步" else ""

    private fun saveFailure(script: Script, reason: String, privateScreen: Boolean) {
        if (!trialRun && !auxiliary) {
            event("ISSUE", if (privateScreen) "需要人工接管" else reason)
            runCatching { store.saveTrace(script,trace.toList()) }
        }
        pausedPoint = null
        missedTemplate = null
        lines.clear()
        lastFailure = reason
        if (privateScreen) lastFrame = null
        failureImage = runCatching {
            val bytes=lastFrame.takeIf { script.recovery.keepFailure }
            val strip=if (bytes == null || auxiliary) null else runCatching {
                timeline.encode(SystemClock.uptimeMillis())
            }.getOrNull()
            store.failure(script,currentStep,reason,bytes,strip,if (trialRun || auxiliary) emptyList() else trace.toList())
        }.getOrDefault("")
        timeline.clear()
    }

    private suspend fun runScript(original: Script, initial: FrameMatcher, rounds: Int, flow: Boolean): Boolean {
        var script = original
        var matcher = initial
        var allVerified = true
        val start = resumeBoundary
        for (round in (start?.round ?: (reviewedRounds+1))..rounds) {
            matcher.numbers.clear()
            script = scheduledVersion(script)
            var offset = if (start != null && start.round == round) start.next else 0
            risky = offset > 0
            submittedInRound = offset > 0
            confirmed = false
            while (true) {
                try {
                    executeSteps(script,matcher,script.steps,round,offset = offset)
                    break
                } catch (revision: ResumeInsertion) {
                    script = revision.script
                    revised[script.executionKey] = script
                    offset = revision.index
                    lines.clear()
                    matcher = FrameMatcher(script, store, vision, lines, scripted = true).also {
                        it.numbers.putAll(matcher.numbers)
                    }
                    risky = true
                    acted = true
                    submittedInRound = true
                    confirmed = false
                    lastFailure = ""
                    failureImage = ""
                    journal?.invalidate()
                } catch (signal: ExitBranch) {
                    checkRunningOrPause()
                    if (batchGuard.managed && submittedInRound &&
                        signal.report.exit.action in setOf(BranchAction.DELAY,BranchAction.LATER)) {
                        confirmed = false
                        lastFailure = "本轮已有操作，无法从头重查。请核实结果，或将重查条件放在操作之前"
                        return false
                    }
                    if (unverifiedAction || batchGuard.manualInput) {
                        confirmed = false
                        lastFailure = "操作结果待核实，未采用分支出口"
                        return false
                    }
                    if (!debugging && (script.recovery.returnHome || (flow && assist.betweenParts))) restoreHome(script,matcher)
                    if (unverifiedAction || batchGuard.manualInput) {
                        confirmed = false
                        lastFailure = "还原页面后操作结果待核实"
                        return false
                    }
                    branchReport = signal.report
                    batchGuard.explicitCondition = true
                    confirmed = signal.report.exit.action == BranchAction.DONE
                    skippedByRule = !confirmed
                    lastFailure = if (confirmed) "" else signal.report.reason
                    return confirmed
                } catch (skip: SkipScript) {
                    checkRunningOrPause()
                    if (skip.viaHome) restoreHome(script,matcher)
                    skippedByRule = true
                    confirmed = false
                    lastFailure = skip.reason
                    return false
                } catch (e: Recover) {
                    matcher.numbers.clear()
                    checkRunningOrPause()
                    if (e.mode == FailureMode.RESTART) {
                        attempt++
                        onProgress(round,currentStep,"重启游戏 $attempt/${script.recovery.limit}")
                        requireNotNull(relaunch).invoke(script)
                    } else {
                        restoreHome(script,matcher)
                        if (e.mode == FailureMode.HOME_SKIP) {
                            lastFailure = e.reason
                            return false
                        }
                        attempt++
                    }
                    confirmed = false
                }
            }
            if (!debugging && (script.recovery.returnHome || (flow && assist.betweenParts))) restoreHome(script,matcher)
            allVerified = allVerified && confirmed
            if (flow && !trialRun && allVerified && !unverifiedAction && !batchGuard.manualInput &&
                round < rounds) {
                // A missing optional target does not invalidate a later verified receipt.
                // Receipt timeouts and manual skips set unverifiedAction and stay excluded.
                onVerifiedRound?.invoke(round)
                // Two-frame verification will check both the old result and the new target.
                if (!script.recovery.returnHome && !assist.betweenParts && currentStep == script.steps.size)
                    runCatching { journal?.save(scheduledVersion(script),round+1,rounds,0,true) }
            }
        }
        confirmed = allVerified
        if (!matchedAnyTarget && skippedSteps > 0) {
            skippedByRule = true
            lastFailure = "仅有可选目标，均未出现"
            return false
        }
        return true
    }

    private suspend fun checkRunningOrPause() {
        release()
        awaitRunning()
    }

    private suspend fun runHelper(id: String, rule: PopupRule? = null) {
        val helper = helpers[id] ?: error("恢复脚本不可用，请检查游戏和录制步骤")
        checkScript(helper,1,null)
        val matcher = FrameMatcher(helper,store,vision)
        auxiliary = true
        activePopup = rule
        try {
            helper.steps.forEachIndexed { i, item ->
                // A reconnect must match a live retry label. Never fall back to a similar image.
                val action = if (rule?.kind == PopupKind.NETWORK && item.kind == Kind.TAP_TEXT)
                    item.copy(image = "", otherwiseText = "", otherwiseImage = "") else item
                execute(helper,matcher,action.copy(timeoutMs = minOf(item.timeoutMs,12_000), allowRetry = false),
                    currentRound,currentStep,helper.steps.getOrNull(i+1))
            }
        } catch (miss: Miss) {
            // Never apply the parent script's skip/restart policy to a failed recovery action.
            error("响应脚本目标或结果未确认，请手动处理")
        } finally { auxiliary = false; activePopup = null }
    }

    private fun identifyPopup(labels: List<Label>) = selectPopup(assist.popups,popupWords(labels), scripted = !auxiliary)

    private suspend fun popup(
        script: Script, labels: List<Label>, pending: Boolean = false,
        window: AdaptiveWait? = null,
        belongsToScript: (PopupRule) -> Boolean = { false },
    ): Boolean {
        if (auxiliary) {
            if (activePopup == null) check(identifyPopup(labels) == null) { "返回主页时出现弹窗，请手动处理" }
            return false
        }
        val rule = identifyPopup(labels) ?: return false
        if (trialRun || rule.scriptId == script.id) return false
        if (labels.loading()) { waitWhileRunning(350); return true }
        if (belongsToScript(rule)) return false
        fun guardExtraWait() = check(window?.extraPhase(SystemClock.uptimeMillis()) != true) {
            "已进入额外等待，出现弹窗，请手动处理"
        }
        guardExtraWait()
        rule.requireHelper(helpers[rule.scriptId])
        val n = popupBudget.take(rule,pending || unverifiedAction || (acted && !confirmed))
        val label = "${rule.kind.label} · ${rule.title} · $n/${rule.limit}"
        onProgress(currentRound,currentStep,label)
        event("POPUP",label)
        if (rule.kind == PopupKind.NETWORK) waitWhileRunning(1_000L * n)
        guardExtraWait()
        runHelper(rule.scriptId,rule)
        waitWhileRunning(if (rule.kind == PopupKind.NETWORK) 1_500L else 500L)
        return true
    }

    private fun guardPopupTap(labels: List<Label>, hit: Hit) {
        val rule = activePopup ?: return
        check(identifyPopup(labels) == rule && !labels.loading()) { "弹窗已变化，请人工核对" }
        if (rule.learnedFrom.isNotEmpty()) {
            val helper = requireNotNull(helpers[rule.scriptId])
            check(noticeHeading(labels,helper.game)?.let { matchesText(it.text,rule.title) } == true &&
                closeAreaClear(labels,hit.x,hit.y)) { "公告标题或关闭区域已变化，请手动核对" }
        }
        val area = android.graphics.Rect(hit.x-48,hit.y-24,hit.x+48,hit.y+24)
        check(labels.none { android.graphics.Rect.intersects(area,it.box) && consequential.containsMatchIn(it.text) }) {
            "弹窗按钮涉及领取或兑换，请手动处理"
        }
    }

    private suspend fun restoreHome(script: Script, matcher: FrameMatcher) {
        var used = false
        while (true) {
            awaitRunning()
            try {
                check(assist.ready) { "未设置主页，请停止后在预览中设置" }
                onProgress(currentRound,currentStep,"确认游戏主页")
                var matches = 0
                val deadline = SystemClock.uptimeMillis()+12_000
                while (SystemClock.uptimeMillis() < deadline) {
                    checkRunning()
                    verify(script)
                    val frame = if (matches == 0) capture() else independentFrame(null,deadline)
                    try {
                        val labels = matcher.read(frame)
                        checkRunning()
                        if (popup(script,labels)) { matches = 0; continue }
                        if (home.visible(assist,frame,labels)) {
                            if (++matches >= 2) return
                        } else {
                            matches = 0
                            if (!used && !labels.loading() && labels.isNotEmpty() &&
                                assist.returnId.isNotBlank() && assist.returnId != script.id &&
                                SystemClock.uptimeMillis() >= deadline-9_000) {
                                used = true
                                runHelper(assist.returnId)
                                break
                            }
                        }
                    } finally { frame.recycle() }
                    delay(350)
                }
                if (SystemClock.uptimeMillis() >= deadline) error("未确认主页，请手动返回主页后继续")
            } catch (e: Interrupted) { continue }
            catch (e: CancellationException) { throw e }
            catch (e: Finished) { throw e }
            catch (e: Exception) {
                release()
                used = true
                val reason = e.message ?: "无法返回主页"
                saveFailure(script,reason,e is ManualScreen)
                if (gate.acknowledged(State.RUNNING)) onPause(reason)
            }
        }
    }

    private fun record(script: Script, result: String, verified:Boolean=false) {
        store.recordResult(script, result)
        runCatching { store.saveTrace(script,trace.toList(),verified) }
    }

    /** Every loop iteration or branch owns its cursor. A skip cannot consume a parent step. */
    private suspend fun executeSteps(
        script: Script, matcher: FrameMatcher, items: List<Step>, round: Int, parent: Int? = null,
        offset: Int = 0, completion: Step? = null,
    ) {
        var i = if (parent == null) debug?.start ?: offset else 0
        // A section bounds the root cursor, including jumps. Nested actions belong to their parent.
        val section = debug?.section.takeIf { parent == null }
        while (i < items.size && section?.allows(i) != false) {
            val index = parent ?: (i + 1)
            try {
                val active=if (i==0 && completion!=null)
                    FrameMatcher(script,store,vision,lines,completionParent=completion,scripted=matcher.scripted) else matcher
                execute(script, active, items[i], round, index, items.getOrNull(i+1), nested = parent != null)
                if (parent == null && items[i].enabled) debug?.completed(i)
                i++
            } catch (skip: SkipSteps) {
                journal?.invalidate()
                val count = minOf(skip.additional + 1, items.size - i)
                skippedSteps += count
                confirmed = false
                val destination = if (!skip.afterInput && items[i].onTimeout == TimeoutAction.JUMP)
                    "，跳转至本层第 ${i + count + 1} 步「${items[i + count].name}」" else ""
                reportSkip(if (skip.afterInput) "结果未核实，按设置继续" else "目标未出现，跳过 $count 步$destination")
                i += count
            }
        }
    }

    private fun reportSkip(reason: String) {
        event("SKIP",reason)
        onProgress(currentRound,currentStep,reason)
    }

    private suspend fun execute(
        script: Script, matcher: FrameMatcher, step: Step, round: Int, index: Int, next: Step?, nested: Boolean = false
    ) {
        if (!step.enabled) return
        if (!auxiliary) { currentStep = index; currentRound = round }
        val run = debug ?: return executeBody(script,matcher,step,round,index,next)
        check(!auxiliary) { "调试时不会执行辅助脚本" }
        val stopHere = run.enter(index-1,step,next,nested)
        try {
            if (stopHere) {
                release()
                if (gate.acknowledged(State.RUNNING)) {
                    onPause("调试 · 第 $index 步" + (if (nested) " 子步骤" else "") + " · ${step.name}")
                }
            }
            while (true) {
                val point = checkNotNull(run.point)
                try {
                    executeBody(point.script,matcher,point.step,round,index,next)
                    return
                } catch (change: DebugChange) {
                    when (change.command) {
                        DebugRun.Command.REPLACE -> lines.clear()
                        DebugRun.Command.SKIP -> {
                            confirmed = false
                            unverifiedAction = true
                            onProgress(round,index,"已手动跳过")
                            return
                        }
                    }
                }
            }
        } finally { run.leave() }
    }

    private suspend fun executeBody(script: Script, matcher: FrameMatcher, step: Step, round: Int, index: Int, next: Step?) {
        awaitRunning()
        event(step.kind.name,step.name.take(60),round,index)
        onProgress(round, index, step.name)
        waitWhileRunning(step.delayMs) { remaining ->
            // A long pre-delay otherwise has no display activity until the first image
            // check. valid() only pulses the owned, visible virtual display. No input.
            device.valid(script.game.pkg)
            onProgress(round,index,"${step.name} · 操作前等待，还剩 ${(remaining+999)/1000} 秒")
        }
        if (step.delayMs >= 5_000) onProgress(round,index,step.name)
        when (step.kind) {
            Kind.STOP -> throw Finished("脚本已结束")
            Kind.LOOP -> if (step.demonstratedWidth == 0) repeat(step.count) {
                event("ITERATION","第 ${it+1}/${step.count} 次")
                executeSteps(script, matcher, currentChild(script,step).yes, round, index)
            } else {
                val bodies = step.yes.chunked(step.demonstratedWidth)
                for ((n, body) in bodies.withIndex()) {
                    val title = "录制循环 · 第 ${n+1}/${bodies.size} 轮"
                    event("ITERATION",title)
                    onProgress(round, index, title)
                    val guard = step.exitGuard(body.first())
                    if (guard != null) {
                        val hit = perform(script, matcher, guard, next = null, inject = false) {
                            onProgress(round, index, "$title · 核对结束条件")
                        }
                        if (!hit.positive) {
                            if (!auxiliary) { matchedAnyTarget = true; confirmed = true; batchGuard.explicitCondition = true }
                            reportSkip("已连续两次确认结束标志，跳过剩余 ${bodies.size-n} 轮")
                            break
                        }
                    }
                    executeSteps(script, matcher, body, round, index)
                }
            }
            Kind.IF -> {
                // Forget the previous assignment even when this observation times out and skips.
                step.numberRule?.let { matcher.numbers.remove(it.name) }
                val hit = perform(script, matcher, step, next = null, inject = false) {}
                step.numberRule?.let { rule ->
                    val result = checkNotNull(hit.reading)
                    matcher.numbers[rule.name] = result.value
                    val message = "${rule.name} = ${result.value} · 原值 ${result.raw}"
                    event("NUMBER", message)
                    onProgress(round,index,message)
                    if (rule.use == com.konpaku.autoapp.data.NumberUse.SAVE) return
                }
                if (!auxiliary) matchedAnyTarget = true
                val branch = if (step.pageRoutes.isNotEmpty()) {
                    val page = checkNotNull(hit.page) { "页面尚未确认" }
                    val actions = step.actionsAtPage(page)
                    onProgress(round, index, "页面「${step.yes[page].name}」 · " +
                        (actions.singleOrNull()?.name ?: "按设置跳过"))
                    actions
                } else if (hit.positive) currentChild(script,step).yes else currentChild(script,step).no
                val choice = if (step.pageRoutes.isNotEmpty()) "页面「${step.yes[checkNotNull(hit.page)].name}」"
                    else if (hit.positive) "条件成立" else "条件不成立"
                event("BRANCH",choice+" → "+(branch.firstOrNull { it.enabled }?.name ?: "空分支"))
                if (!auxiliary && step.completionGuard != null && !hit.positive)
                    reportSkip("连续两帧确认「${step.otherwiseText}」及页面标志，跳过 ${step.yes.size} 步")
                if (!auxiliary && branch.none { it.enabled }) {
                    confirmed = true
                    batchGuard.explicitCondition = true
                }
                val rounds = hit.reading?.rounds ?: 1
                repeat(rounds) { iteration ->
                    if (rounds > 1) event("ITERATION", "数值循环 · 第 ${iteration+1}/$rounds 次")
                    val body = if (step.numberRule == null) branch else currentChild(script,step).let {
                        if (hit.positive) it.yes else it.no
                    }
                    executeSteps(script, matcher, body, round, index,
                        completion=step.takeIf { hit.positive && it.completionGuard!=null })
                }
                if (!auxiliary) step.exitAfter(hit.positive,hit.reading)?.let {
                    event("EXIT",it.reason)
                    onProgress(round,index,it.reason)
                    throw ExitBranch(it)
                }
            }
            else -> {
                val hit = perform(script, matcher, step, next, step.kind != Kind.WAIT_IMAGE && step.kind != Kind.WAIT_TEXT) { phase ->
                    onProgress(round, index, "${step.name} · $phase")
                    if (trace.lastOrNull()?.endsWith("\tRESULT\t$phase")!=true) event("RESULT",phase,round,index)
                }
                if (!auxiliary) {
                    if (!hit.positive) {
                        event("SKIP", if (hit.manualArrival)
                            "已手动到达并核对，未再次点击" else "命中明确的跳过条件")
                        batchGuard.explicitCondition = true
                        journal?.invalidate()
                    }
                    matchedAnyTarget = true
                    confirmed = !hit.positive || step.kind == Kind.WAIT_TEXT ||
                        step.kind == Kind.WAIT_IMAGE || (step.verifyResult && step.resultMarker(next) != null)
                    if (!trialRun && !batchGuard.manualInput && script.steps.getOrNull(index - 1) === step && hit.positive &&
                        confirmed && !unverifiedAction && !hit.approval) {
                        runCatching { journal?.save(scheduledVersion(script),round,totalRounds,index,queued) }
                    }
                }
            }
        }
    }

    private class Target(
        val hit: Hit,
        val reference: Bitmap? = null,
        val labels: List<Label> = emptyList(),
        var iconSample: ByteArray? = null,
        val calibration: Enhancement? = null,
        val optimized: OptimizedIcon? = null,
        val relocation: NavigationOffset? = null,
    ) {
        var observed: FrameStamp? = null
        var clicks = 1
        var clickedAt = 0L
        var reachedOnce = false
        val watch = OutcomeWatch(SystemClock.uptimeMillis(), reference != null)
        var interrupted = false
    }

    /** A normal resume never replays a dispatched tap. A separately confirmed extra
     * tap is bound to this lookup and must re-match the original target. */
    private suspend fun perform(
        script: Script, matcher: FrameMatcher, step: Step, next: Step?, inject: Boolean, progress: (String) -> Unit,
    ): Hit {
        // Catch a repaired child here, below the IF / LOOP call stack. Its already executed
        // siblings, phase, round, loop cursor and parent branch are never replayed.
        if (auxiliary || trialRun) return performLookup(script,matcher,step,next,inject,progress)
        var temporary: Step? = null
        while (true) {
            val current=scheduledVersion(script)
            val target=currentChild(current,step)
            try {
                return StepLookup(current,matcher,temporary ?: target,next?.let { currentChild(current,it) },
                    inject,progress,target).run()
            } catch (change: ChildEdit) {
                val point=change.point
                check(point.script === current && point.target === target && point.round==currentRound &&
                    point.index==currentStep-1 && (point.nested || change.currentOnly)) { "子步骤位置已改变" }
                if (change.currentOnly) {
                    journal?.invalidate()
                    lines.clear()
                    temporary = point.address.step(change.update)
                    continue
                }
                temporary = null
                adoptRevision(current,change.update,point.address,change.resume)
                lastFrame=null
                lastFailure=""
                failureImage=""
                lines.clear()
                progress("重新核对子步骤 · ${change.resume.label(change.update)}")
            }
        }
    }

    private suspend fun performLookup(
        script: Script, matcher: FrameMatcher, step: Step, next: Step?, inject: Boolean, progress: (String) -> Unit,
    ): Hit = StepLookup(script,matcher,step,next,inject,progress).run()

    // Isolate the dispatch state per invocation, including nested calls. Keep the cleanup
    // outside the suspending retry loop so exceptions unwind through one small finally.
    private inner class StepLookup(
        private val script: Script, private val matcher: FrameMatcher, private val step: Step,
        private val next: Step?, private val inject: Boolean, private val progress: (String) -> Unit,
        private val originalStep: Step = step,
    ) {
        private val result = if (step.verifyResult) step.resultMarker(next?.let(::observation)) else null
        private var receiptOverride: Outcome? = null
        private var replayBefore: ByteArray? = null

        /** No extra captures or input. SDK-only frames never populate lastFrame. */
        private fun retain(before:ByteArray?, after:ByteArray?) {
            if (before == null || !store.replayEvidence.enabled || trialRun || debugging || auxiliary ||
                gate.state != State.RUNNING || batchGuard.manualInput || batchGuard.assisted ||
                step !== originalStep || step.pageRoutes.isNotEmpty() || step.numberRule?.source?.isNotEmpty()==true ||
                shifted != null || trial != null || receiptOverride != null || corrected[step] != null) return
            runCatching {
                val root=currentStep-1
                val address=if (script.steps.getOrNull(root) === step) StepAddress(root)
                    else script.simulationPositions().singleOrNull {
                        it.root==root && it.step(script) === step
                    } ?: return
                store.replayEvidence.save(script,address,result,before,after)
            }
        }
        private var sent: Target? = null
        private val cursor = step.listSearch?.let(::ListCursor)
        private var attempted = false
        // One invocation, one attempt. Never put an automatic trial in the persistent
        // correction map used by a user who has explicitly edited the paused step.
        private var trial: RepairTrial? = null
        private var shifted: NavigationOffset? = null
        private var trialAttempted = false
        private var recovering: VerifiedProgress? = null
        private var restartRequested = false
        private val stats = book(script,step)
        // The same history is used for pacing and deadlines. Trials and helper scripts have no book.
        private val track = stats?.let { runCatching { it.track(step) }.getOrNull() }
        private var seconds = if (stats != null) vision.adaptiveWaitSeconds else 0
        private var observed: AdaptiveWait? = null
        private fun window(verifying: Boolean): AdaptiveWait {
            val timeout = if (verifying && step.outcome == null) maxOf(step.timeoutMs,next?.timeoutMs ?: 0L)
                else step.timeoutMs
            val typical = track?.typical(stats?.version ?: 0L,verifying) ?: 0L
            val cap = step.extraWaitLimit(seconds,script.recovery.mode,verifying)
            return AdaptiveWait(SystemClock.uptimeMillis(),timeout,cap,typical).also { observed = it }
        }
        private val start = SystemClock.uptimeMillis()
        private var locatedAt = 0L
        private var recorded = false
        private fun mark(status: AttemptResult) {
            val history = stats ?: return
            if (recorded || sent?.interrupted == true || gate.state != State.RUNNING) return
            recorded = true
            val now = SystemClock.uptimeMillis()
            val found = if (locatedAt == 0L) now else locatedAt
            val verificationTime = if (sent != null) now-found else 0L
            runCatching { history.record(step,status,found-start,verificationTime,observed?.extraUsed(now) ?: 0L) }
        }

        suspend fun run(): Hit = try {
            lookupLoop()
        } finally {
            sent?.reference?.recycle()
        }

        private suspend fun follow(permit: NavigationPermit) {
            progress("确认当前位置与录制页面")
            NavigationVision(script,store,vision).returnTo(step,permit,
                capture={
                    checkRunning()
                    check(!batchGuard.manualInput) { "已手动接管" }
                    verify(script)
                    independentFrame(null,SystemClock.uptimeMillis()+1_500L)
                },
                tap={ edge, nav, hit ->
                    verify(script)
                    gesture(script,nav,hit) {
                        verify(script)
                        check(!batchGuard.manualInput) { "已手动接管" }
                        attempted=true
                        acted=true
                        confirmed=false
                        unverifiedAction=true
                        batchGuard.assisted=true
                        event("ROUTE","${edge.from} → ${edge.to} · ${nav.text}")
                    }
                },
                arrived={ edge ->
                    attempted=false
                    unverifiedAction=false
                    event("RESULT","连续确认到达「${edge.to}」")
                    progress("已返回「${edge.to}」")
                })
            checkRunning()
            verify(script)
            lines.clear()
            progress("路径已核实 · 重新查找当前目标")
        }

        private suspend fun shiftTarget(relocation: NavigationOffset): Target {
            // No retry reference or calibration sample, including after a user resume.
            check(inject && result!=null)
            val hit=relocation.confirm(capture={
                checkRunning()
                verify(script)
                check(!batchGuard.assisted && !batchGuard.manualInput) { "已手动接管" }
                independentFrame(null,SystemClock.uptimeMillis()+1_500L)
            },record={ proof ->
                event("SHIFT",proof)
                store.saveTrace(script,trace.toList())
                progress(proof)
            })
            return Target(hit,relocation=relocation)
        }

        private suspend fun recoverPosition(last: VerifiedProgress) {
            if (restartRequested) {
                checkRunning()
                restartRequested = false
                checkNotNull(journal).consume(script,last)
                attempt++
                risky = true
                lastFrame = null
                progress("重启并核对断点 $attempt/${script.recovery.limit}")
                checkNotNull(relaunch).invoke(script)
            }
            val deadline = SystemClock.uptimeMillis() + step.timeoutMs.coerceIn(3_000L,30_000L)
            while (true) {
                checkRunning()
                try {
                    last.verify(script,device,store,vision)
                    break
                } catch (pending: ScenePending) {
                    if (SystemClock.uptimeMillis() >= deadline) throw pending
                    waitWhileRunning(500)
                }
            }
            checkRunning()
            lines.clear()
            recovering = null
        }

        private val manualRetry = ManualRetry()

        private fun preparePrompt() {
            if (attempted && sent != null && result != null && step.kind.isTap() && shifted == null &&
                !debugging && !trialRun && !auxiliary && recovering == null && decision == null && receiptEdit == null) {
                prompt = TapPrompt(scheduledVersion(script),step,manualRetry.available(step))
            }
        }

        private suspend fun tapOnce(target:Target, marker:Outcome) {
            check(manualRetry.available(step))
            fun sample(image:Bitmap) {
                check(image.width == script.game.width && image.height == script.game.height) { "屏幕规格已变化" }
                val labels = matcher.read(image)
                check(!labels.loading()) { "页面仍在加载" }
                check(!matcher.arrived(marker,image,labels,beforeTap=true)) { "已发现结果，请继续核实" }
                val hit = matcher.find(step,image,labels)
                check(matchingRetry(target.hit,hit,matcher.matchCount)) { "原目标不再唯一或位置已变化" }
            }
            checkRunning()
            verify(script)
            val first = capture(script.game.pkg)
            try {
                sample(first)
                delay(250)
                checkRunning()
                verify(script)
                val fresh = independentFrame(script.game.pkg,SystemClock.uptimeMillis()+1_500L)
                try {
                    sample(fresh)
                    check(matcher.sameTarget(first,fresh,target.hit)) { "目标仍在变化" }
                    checkRunning()
                    gesture(script,step,target.hit) {
                        verify(script)
                        manualRetry.take(step)
                        target.clicks++
                    }
                    target.clickedAt = SystemClock.uptimeMillis()
                    target.watch.defer(target.clickedAt)
                } finally { fresh.recycle() }
            } finally { first.recycle() }
        }

        private suspend fun lookupLoop(): Hit {
            while (true) {
                if (gate.state == State.PAUSING) preparePrompt()
                awaitRunning(sent)
                prompt = null
                insertion = null
                receipt = null
                val choice = decision
                if (choice != null) {
                    decision = null
                    val (point,action) = choice
                    val target = checkNotNull(sent)
                    check(point.script === scheduledVersion(script) && point.step === step && attempted && point.allows(action))
                    if (!runCatching { device.valid(script.game.pkg) }.getOrDefault(false)) {
                        lastFailure = "虚拟屏已断开，本次手动选择已取消"
                        preparePrompt()
                        if (gate.acknowledged(State.RUNNING)) onPause(lastFailure)
                        continue
                    }
                    manualTouch()
                    journal?.invalidate()
                    target.interrupted = true
                    target.watch.suspendRetries()
                    target.iconSample = null
                    trial = null
                    pausedPoint = null
                    event("MANUAL","人工协助 · ${action.label}")
                    progress("人工协助 · ${action.label}")
                    when (action) {
                        TapDecision.ACCEPT -> {
                            lastFailure = ""
                            failureImage = ""
                            return target.hit
                        }
                        TapDecision.STEP, TapDecision.SCRIPT -> {
                            unverifiedAction = true
                            missingReceipt = true
                            if (action == TapDecision.SCRIPT) throw SkipScript("人工跳过本脚本",false)
                            throw SkipSteps(0,true)
                        }
                        TapDecision.RETRY -> try {
                            tapOnce(target,receiptOverride ?: requireNotNull(result))
                        } catch (e: CancellationException) { throw e }
                        catch (e: Finished) { throw e }
                        catch (_: Interrupted) { continue }
                        catch (e: Exception) {
                            release()
                            lastFailure = "手动重试未确认 · ${e.message ?: "请核对现场"}"
                            preparePrompt()
                            if (gate.acknowledged(State.RUNNING)) onPause(lastFailure)
                            continue
                        }
                    }
                }
                receiptEdit?.let { edit ->
                    receiptEdit = null
                    val dispatched = checkNotNull(sent)
                    val source = scheduledVersion(script)
                    check(attempted && edit.point.script === source && edit.point.step === currentChild(source,step) &&
                        edit.point.address.root == currentStep-1 && !trialRun && !auxiliary && recovering == null)
                    dispatched.interrupted = true
                    dispatched.watch.suspendRetries()
                    dispatched.iconSample = null
                    trial = null
                    receiptOverride = edit.result
                    if (edit.update != null) adoptRevision(source,edit.update,edit.point.address)
                    lines.clear()
                    progress("已更新完成条件 · 仅检查结果")
                }
                childEdit?.let { change ->
                    childEdit=null
                    check(!attempted && sent==null && !trialRun && !auxiliary && recovering==null)
                    throw change
                }
                inserted?.let { revision ->
                    check(sent == null && !trialRun && !auxiliary && revision.script.id == script.id)
                    inserted = null
                    throw revision
                }
                if (sent == null && debug?.point?.dispatched == true)
                    throw Finished("触控已尝试发送，缺少结果标志，调试已停止以避免重复操作")
                if (sent == null && attempted)
                    throw Finished("已停止 · 触控可能已发送且没有结果标志，请手动核对，避免重复操作")
                try {
                    val arrival = reached
                    reached = null
                    pausedPoint = null
                    missedTemplate = null
                    if (arrival != null) {
                        check(!auxiliary && sent == null && arrival == script.livePoint(currentStep-1,step,false))
                        arrival.verifyLive(script, device, store, vision)
                        checkRunning()
                        progress("已核对手动到达的目标页")
                        return Hit(0,0,positive=false,manualArrival=true)
                    }
                    val previous = sent
                    if (previous != null) {
                        val check = receiptOverride
                        val rule = if (check == null) step else step.copy(outcome = check, allowRetry = false)
                        confirm(script, matcher, rule, next, check ?: requireNotNull(result), previous, window(true), progress)
                        if (shifted!=null) {
                            event("SHIFT","偏移后已核实完成条件 · 原脚本未改动")
                            progress("偏移修复已验证")
                        }
                        mark(AttemptResult.VERIFIED)
                        val clean = attempted && !previous.interrupted && gate.state == State.RUNNING &&
                            !batchGuard.manualInput && !batchGuard.assisted
                        if (clean && previous.optimized==null && previous.calibration==null)
                            retain(replayBefore,lastFrame)
                        trial?.let { current ->
                            if (clean && current.confirmed(store)) progress("已验证修复结果 · 可在设置撤销")
                            else progress("未保留试用蒙版，已恢复原规则")
                        }
                        previous.optimized?.let { optimized ->
                            if (clean && previous.iconSample != null && optimized.confirm(store)) progress("已验证自动优化 · 可在设置中撤销")
                            else progress("未保留优化蒙版，已恢复原规则")
                        }
                        previous.iconSample?.takeIf { clean }?.let { sample ->
                            // A failed save must never result in dispatching this tap a second time.
                            val learn = autoOptimize && step.eligibleForOptimization()
                            runCatching {
                                val added = store.rememberIcon(script,step,sample,previous.calibration,distinctOnly=learn)
                                val first = learn && checkedSamples.add(script.id to currentStep)
                                if (learn && (added || first) && previous.optimized == null &&
                                    store.optimizeSuccessfulIcon(script,currentStep-1,step,vision,stats?.version ?: 0L))
                                    progress("已筛选图标蒙版 · 原规则未命中时将复核")
                                else if (previous.calibration != null) progress("已验证并保存图标蒙版")
                            }
                        }
                        return previous.hit
                    }
                    recovering?.let { last ->
                        recoverPosition(last)
                    }
                    val relocation=shifted
                    val target = if (relocation==null) {
                        locate(script, matcher, step, inject, result, window(false), progress,trial?.fix,cursor)
                    } else {
                        shiftTarget(relocation)
                    }
                    locatedAt = SystemClock.uptimeMillis()
                    if (!inject || !target.hit.positive)
                        mark(if (target.hit.positive) AttemptResult.VERIFIED else AttemptResult.OPTIONAL)
                    if (!inject || !target.hit.positive) {
                        if (!inject && target.hit.positive) retain(lastFrame,null)
                        return target.hit
                    }
                    if (result != null && store.replayEvidence.enabled && !trialRun && !auxiliary) replayBefore=lastFrame
                    try {
                        gesture(script, step, target.hit) {
                            if (relocation!=null) {
                                verify(script)
                                check(!batchGuard.assisted && !batchGuard.manualInput) { "已手动接管" }
                                batchGuard.assisted=true
                            }
                            // Before this callback no DOWN was attempted, including a pause during journal I/O.
                            attempted = true
                            if (result != null) {
                                target.observed = latestStamp
                                sent = target
                            } else missingReceipt = true
                            if (!auxiliary) {
                                acted = true
                                if (!step.navigationTarget() || target.hit.approval) risky = true
                                if (result == null && target.hit.approval) unverifiedAction = true
                            }
                        }
                    } finally {
                        if (sent !== target) target.reference?.recycle()
                    }
                    target.clickedAt = SystemClock.uptimeMillis()
                    val plan = step.clicks
                    if (useClickPolicy && !auxiliary && plan?.mode == ClickMode.COUNT) {
                        while (target.clicks < plan.count) {
                            // A pause ends this burst. Never resume at coordinates from before a handover.
                            var gap = plan.intervalMs
                            while (gap > 0L) {
                                checkRunning()
                                val slice = minOf(50L,gap)
                                delay(slice)
                                gap -= slice
                            }
                            checkRunning()
                            verify(script)
                            progress("连续点击 ${target.clicks + 1}/${plan.count}")
                            gesture(script,step,target.hit) { target.clicks++ }
                        }
                    }
                    if (result == null) return target.hit
                    target.watch.defer(SystemClock.uptimeMillis())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Finished) {
                    throw e
                } catch (_: Interrupted) {
                    trial = null
                    if (shifted!=null && !attempted) {
                        sent=null
                        shifted=null
                    }
                    seconds = 0
                    recorded = true
                    sent?.iconSample = null
                    sent?.watch?.suspendRetries()
                    if (debug?.point?.dispatched == false) {
                        sent?.reference?.recycle()
                        sent = null
                    }
                } catch (e: Exception) {
                    seconds = 0
                    sent?.iconSample = null
                    sent?.watch?.suspendRetries()
                    release()
                    if (auxiliary) throw e
                    if (e is Miss && sent != null && (!trialRun || realSection) && !auxiliary &&
                        gate.state == State.RUNNING && shifted == null) {
                        when (step.clicks?.timeout ?: ReceiptTimeout.PAUSE) {
                            ReceiptTimeout.PAUSE -> Unit
                            ReceiptTimeout.STOP -> throw Finished("结果超时 · 已按设置停止")
                            ReceiptTimeout.NEXT, ReceiptTimeout.SCRIPT -> {
                                mark(AttemptResult.RESULT_MISS)
                                unverifiedAction = true
                                missingReceipt = true
                                journal?.invalidate()
                                event("SKIP","点击已发送，结果超时未确认")
                                if (step.clicks?.timeout == ReceiptTimeout.SCRIPT)
                                    throw SkipScript("结果超时，按设置跳过脚本",false)
                                throw SkipSteps(0,true)
                            }
                        }
                    }
                    if (e !is Miss) recorded = true
                    var reason = "${step.name} · ${e.message ?: "服务已断开"}"
                    if (shifted!=null) {
                        val detail=if (attempted) "偏移操作已尝试，仅检查结果，不会重发" else "偏移修复已中止，未点击"
                        event("SHIFT",detail)
                        reason+=" · $detail"
                        if (!attempted) {
                            sent=null
                            shifted=null
                        }
                    }
                    if (trial != null) {
                        trial = null
                        reason += " · 试用未通过，已恢复原规则"
                    }
                    val lookupMiss = e is Miss && sent == null && gate.state == State.RUNNING
                    val targetMiss = !trialRun && lookupMiss
                    val policyMiss = (!trialRun || realSection) && lookupMiss
                    if (!attempted && sent == null && !trialRun && !unverifiedAction && recovering == null &&
                        !batchGuard.manualInput &&
                        (e is GameLeftScreen || (targetMiss && risky && e.absent)) &&
                        gate.state == State.RUNNING && step.onTimeout == TimeoutAction.INHERIT &&
                        script.recovery.mode == FailureMode.RESTART && relaunch != null &&
                        attempt < script.recovery.limit && script.steps.getOrNull(currentStep-1) === step) {
                        val point = journal?.read(script)
                        if (point != null && point.next == currentStep-1 && point.round == currentRound) {
                            if (targetMiss) mark(AttemptResult.TARGET_MISS)
                            recovering = point
                            restartRequested = true
                            continue
                        }
                    }
                    if (targetMiss && step.lostJump) reason += "，原跳转目标已失效，请重新设置超时处理"
                    if (policyMiss && step.onTimeout.skips) {
                        // A transition, a late match, and an unconfirmed dispatch are not absence.
                        val viaHome = step.onTimeout == TimeoutAction.HOME_SKIP
                        val skipScript = viaHome || step.onTimeout == TimeoutAction.SKIP_SCRIPT
                        when {
                            !e.absent -> reason += "，加载中或目标尚未稳定，未自动跳过"
                            skipScript && unverifiedAction -> reason += "，上次操作待核实，未跳过脚本"
                            viaHome && realSection -> reason += "，区间内不运行外部回主页脚本"
                            viaHome && !assist.ready -> reason += "，请先在预览中设为主页"
                            viaHome && risky && !confirmed -> reason += "，未确认前一步结果，无法自动返回主页"
                            else -> {
                                mark(AttemptResult.OPTIONAL)
                                pausedPoint = null
                                failureImage = ""
                                lastFailure = ""
                                lines.clear()
                                if (skipScript) {
                                    reportSkip(step.onTimeout.title)
                                    throw SkipScript(reason,viaHome)
                                }
                                throw SkipSteps(when (step.onTimeout) {
                                    TimeoutAction.SKIP_NEXT -> step.skipCount
                                    TimeoutAction.JUMP -> step.jumpBy - 1
                                    else -> 0
                                })
                            }
                        }
                    }
                    // Distinguish a moved control on this page from a missing page. A trial
                    // can replace the lookup only while the original action is still unsent.
                    if (cursor == null && autoOffset && targetMiss && e.absent && !offsetUsed && !routeUsed && !missingReceipt &&
                        inject && !attempted && result!=null && !unverifiedAction && (!acted || confirmed) &&
                        !batchGuard.assisted && !batchGuard.manualInput && recovering==null && !trialAttempted &&
                        corrected[step]==null && activePopup==null && !script.shared &&
                        script.steps.getOrNull(currentStep-1)===step && script.recovery.mode==FailureMode.PAUSE &&
                        step.offsetLabel()!=null) {
                        val fix=try {
                            NavigationOffset(script,step,store,vision).also { it.probe(checkNotNull(lastFrame)) }
                        } catch (ex:CancellationException) { throw ex }
                        catch (_:Exception) { null }
                        if (fix!=null && gate.state==State.RUNNING) {
                            offsetUsed=true
                            shifted=fix
                            recorded=true
                            progress("检测到导航按钮偏移，正在核对两帧现场")
                            continue
                        }
                        reason+=" · 未通过导航偏移核验"
                    }
                    // A local permit can recover only a *missing* top-level goal, before its dispatch.
                    // Re-enter the normal locate loop at this exact cursor after verifying the last hop.
                    var routeError=false
                    if (cursor == null && targetMiss && e.absent && !routeUsed && !missingReceipt && !attempted &&
                        (!acted || confirmed) && !unverifiedAction && !batchGuard.assisted &&
                        !batchGuard.manualInput && recovering==null && !trialAttempted && corrected[step]==null &&
                        script.steps.getOrNull(currentStep-1)===step && script.recovery.mode==FailureMode.PAUSE &&
                        (!inject || result!=null) && step.navigationGoal()) {
                        val permit=store.navigationPermit(script)
                        if (permit!=null) {
                            routeUsed=true
                            try {
                                follow(permit)
                                continue
                            } catch (cancel:CancellationException) { throw cancel }
                            catch (done:Finished) { throw done }
                            catch (failure:Exception) {
                                routeError=true
                                release()
                                reason+=" · 页面找回中止 · "+when {
                                    attempted -> "导航结果未确认，请手动检查并停止，不会重复派发"
                                    failure is ManualScreen -> "需要人工接管"
                                    failure is IllegalStateException -> failure.message.orEmpty().take(70)
                                    else -> "未核实页面或已被打断"
                                }
                            }
                        }
                    }
                    if (e is Miss) mark(if (sent == null) AttemptResult.TARGET_MISS else AttemptResult.RESULT_MISS)
                    saveFailure(script,reason,e is ManualScreen || routeError)
                    if (skipMaintenance && e is ManualScreen && e.maintenance && !acted && sent == null &&
                        !batchGuard.manualInput && !batchGuard.attemptedInput)
                        throw Finished("维护跳过 · $reason")
                    if (!routeError && targetMiss && !attempted && !acted && !unverifiedAction && recovering == null &&
                        queued && assist.ready && batchGuard.mayDefer(script,step,currentRound,e.absent) &&
                        stillAtHome(script,matcher,step)) {
                        batchGuard.deferred = true
                        lastFailure = "已核对主页，入口未出现 · $reason"
                        throw Finished("本游戏暂缓 · $lastFailure")
                    }
                    val policy = script.recovery
                    if (policyMiss && step.onTimeout == TimeoutAction.STOP) throw Finished("已停止 · $reason")
                    if (policyMiss && step.onTimeout == TimeoutAction.INHERIT) {
                        if (policy.mode == FailureMode.STOP) throw Finished("已停止 · $reason")
                        if (!realSection && policy.mode == FailureMode.HOME_SKIP && assist.ready && !unverifiedAction &&
                            !batchGuard.manualInput && (!risky || confirmed))
                            throw Recover(policy.mode,reason)
                        if (attempt < policy.limit) when (policy.mode) {
                            FailureMode.RETRY -> {
                                attempt++
                                progress("再次查找 $attempt/${policy.limit}")
                                continue
                            }
                            FailureMode.HOME_RETRY, FailureMode.RESTART -> if (!realSection && !risky && !batchGuard.manualInput &&
                                (policy.mode == FailureMode.RESTART && relaunch != null ||
                                    policy.mode == FailureMode.HOME_RETRY && assist.ready))
                                throw Recover(policy.mode,reason)
                            else -> Unit
                        }
                    }
                    if (cursor == null && autoRepair && adaptIcons && targetMiss && inject && !attempted && !unverifiedAction &&
                        !trialAttempted && !batchGuard.assisted && recovering == null &&
                        !batchGuard.manualInput && !debugging && !auxiliary && corrected[step] == null &&
                        policy.mode == FailureMode.PAUSE && step.allowsMaskTrial()) {
                        trialAttempted = true
                        val point = TemplateIncident.at(script,currentStep-1,step,false,failureImage,reason)
                        val proposed = point?.beginMaskTrial(device,store,vision,stats?.version ?: 0L) {
                            reason += " · 已记住的蒙版复核失败，已回退并暂停试用"
                        }
                        if (gate.state != State.RUNNING) continue
                        if (proposed != null && !batchGuard.manualInput && !batchGuard.assisted) {
                            trial = proposed
                            progress(if (proposed.reused) "已重新验证本机蒙版 · 等待点击结果"
                                else "已核对历史、反例和两帧现场 · 试用一次")
                            continue
                        }
                    }
                    // Resuming a result timeout only observes. Even an explicit retry policy
                    // must wait for the user's distinct one-tap command once we have paused.
                    sent?.interrupted = true
                    sent?.watch?.suspendRetries()
                    if (e is ManualScreen) debug?.restrict()
                    if (gate.acknowledged(State.RUNNING)) {
                        if (!routeError && !trialRun && e !is ManualScreen && currentStep > 0 && recovering == null &&
                            (!attempted || sent != null))
                            pausedPoint = script.livePoint(currentStep-1,step,sent != null)
                        if (!routeError && e is Miss) preparePrompt()
                        if (!routeError && e is Miss && !debugging && !trialRun && !auxiliary && attempted &&
                            sent != null && shifted == null && recovering == null && result != null) {
                            val source = scheduledVersion(script)
                            receipt = ReceiptPoint.at(source,currentChild(source,originalStep),currentStep-1,receiptOverride ?: result)
                        }
                        if (!routeError && targetMiss && !debugging && corrected[step] == null && recovering==null)
                            insertion = InsertionPoint.at(script,originalStep,currentStep-1,currentRound,attempted)
                                ?: InsertionPoint.child(script,originalStep,currentStep-1,currentRound,attempted,lastFrame)
                        if (cursor == null && !routeError && targetMiss && !debugging && inject && corrected[step] == null)
                            missedTemplate = TemplateIncident.at(script, currentStep-1, step, attempted, failureImage, reason)
                        if (!debugging) runCatching { store.recordResult(script, "已暂停 · $reason") }
                        onPause(reason)
                    }
                }
            }
        }
    }

    /** Never navigate to manufacture evidence. Require two fresh, safe home observations.
     * A late target, explicit skip marker, popup or ambiguous frame falls back to normal pause. */
    private suspend fun stillAtHome(script: Script, matcher: FrameMatcher, step: Step): Boolean {
        return try {
            repeat(2) { index ->
                if (index > 0) delay(400)
                checkRunning()
                verify(script)
                val frame = if (index==0) capture() else independentFrame(null,SystemClock.uptimeMillis()+1_500L)
                try {
                    val words = matcher.read(frame)
                    if (!safeLearningScreen(words) || identifyPopup(words) != null ||
                        noticeHeading(words,script.game) != null || !home.visible(assist,frame,words) ||
                        matcher.find(step,frame,words) != null || matcher.vetoed) return false
                    val marker = step.resultMarker(script.steps.getOrNull(currentStep))
                    if (marker != null && matcher.arrived(marker,frame,words,beforeTap=true)) return false
                } finally { frame.recycle() }
            }
            checkRunning()
            verify(script)
            !batchGuard.manualInput && !batchGuard.attemptedInput && !batchGuard.assisted
        } catch (e: CancellationException) { throw e }
        catch (e: Finished) { throw e }
        catch (_: Exception) { false }
        finally { lastFrame = null }
    }

    private suspend fun locate(
        script: Script, matcher: FrameMatcher, step: Step, inject: Boolean,
        result: Outcome?, window: AdaptiveWait, progress: (String) -> Unit,
        automatic: TemplateCorrection? = null, cursor: ListCursor? = null,
    ): Target {
        val cadence = ObservationPace(window.typical)
        var loadingUntil = 0L
        val stableObservation = if ((!inject && step.stableObservation) || step.modeChange()) StableObservation() else null
        val parent=matcher.completionParent
        val checkingTask=parent!=null || step.completionGuard!=null
        val scriptedPackage = script.game.pkg.takeIf { matcher.scripted }
        val repair = automatic ?: corrected[step]?.takeIf { cursor == null && it.incident.script === script && inject && !auxiliary }
        val collectIcon = cursor == null && (step.clicks == null || step.clicks.mode == ClickMode.ONCE) &&
            repair == null && adaptIcons && inject && result != null && !auxiliary && !trialRun &&
            !debugging && step.canCollectIcon()
        // For opted-in local icons keep collecting verified samples, but don't let the
        // generic live calibrator bypass a veto or a revoked sidecar before the timeout.
        val optimizedMode = collectIcon && autoOptimize && step.eligibleForOptimization()
        val optimized = if (optimizedMode && !batchGuard.manualInput && !batchGuard.assisted)
            store.optimizedIcon(script,currentStep-1,step,book(script,step)?.version ?: 0L) else null
        val calibration = when {
            optimizedMode -> optimized?.let { IconCalibration(script,step,store,vision,it.mask) }
            collectIcon && step.imageGroup == null && !(autoRepair && step.localIcon()) ->
                IconCalibration(script,step,store,vision)
            else -> null
        }
        var absent = false
        var sawTarget = false
        var endMessage = ""
        cursor?.resetObservation()
        val checks = ObservationProgress(SystemClock.uptimeMillis())
        var priorObservation: FrameStamp? = null
        while (SystemClock.uptimeMillis() < window.deadline) {
            checkRunning()
            absent = false
            verify(script)
            val bitmap = capture(scriptedPackage)
            try {
                val labels = matcher.read(bitmap)
                checkRunning()
                val loading = labels.loading()
                window.observe(SystemClock.uptimeMillis(),loading)?.let(progress)
                if (stableObservation != null || cursor != null) {
                    val stamp = requireNotNull(latestStamp)
                    if (!stamp.follows(priorObservation)) {
                        check(stamp.session == priorObservation?.session) { "核对期间虚拟屏已重建" }
                        delay(60)
                        continue
                    }
                    priorObservation = stamp
                }
                if (!matcher.scripted && checkingTask && (labels.any { Safety.blocked(it.text) } ||
                        Suggestions.privateScreen(labels.map { it.text }))) throw ManualScreen()
                noteFrame(script,labels,step.listSearch?.area ?: step.region,loading,false)
                if (loading) cursor?.resetObservation()
                checks.observed(SystemClock.uptimeMillis(),loading,sawTarget,false)?.let(progress)
                val matched by lazy(LazyThreadSafetyMode.NONE) {
                    if (repair == null) matcher.find(observation(step), bitmap, labels)
                    else repair.find(matcher, bitmap, labels, store, vision)
                }
                var recordedReward: PopupRule? = null
                if (checkingTask && !loading) {
                    check(identifyPopup(labels)==null && noticeHeading(labels,script.game)==null) {
                        "任务页被弹窗遮挡，请处理后继续"
                    }
                }
                if (!checkingTask && popup(script,labels,window=window) { rule ->
                    rule.belongsToScript(inject, observed = { matched != null }, recordedTitle = {
                        matcher.recordedTitle(step,rule.title).also { if (it) recordedReward = rule }
                    })
                }) {
                    stableObservation?.observe(null)
                    cursor?.resetObservation()
                    continue
                }
                val now = SystemClock.uptimeMillis()
                // Manual observations can still explicitly wait for Loading.
                if ((inject || stableObservation != null || step.onTimeout.skips || window.extraPhase(now)) && loading) {
                    stableObservation?.observe(null)
                    if (loadingUntil == 0L) progress("等待加载结束")
                    loadingUntil = now + 500
                } else if (now >= loadingUntil) {
                    var candidate = matched
                    if (matcher.vetoed) sawTarget = true
                    if (cursor != null) {
                        val search = requireNotNull(step.listSearch)
                        check(inject && !auxiliary && parent == null) { "自动辅助动作不支持滚动列表" }
                        if (candidate != null || matcher.vetoed) sawTarget = true
                        val sample = search.area.listSample(bitmap)
                        val choice = if (matcher.vetoed) {
                            cursor.resetObservation()
                            ListDecision.WAIT
                        } else cursor.observe(now,sample,candidate)
                        if (choice != ListDecision.MATCH) {
                            checkRunning()
                            if (choice == ListDecision.SWIPE && window.dispatchAllowed(SystemClock.uptimeMillis())) {
                                progress("滑动列表 ${cursor.count+1}/${search.limit}")
                                checkRunning()
                                verify(script)
                                val drag = search.swipe()
                                val start = drag.events.first()
                                if (gesture(script,drag,Hit(start.x,start.y),retryWindow=window,searchSwipe=true) {
                                    acted = true
                                    cursor.afterSwipe(SystemClock.uptimeMillis(), sample)
                                    event("SCROLL","列表${search.direction.label}滑动 ${cursor.count}/${search.limit}")
                                }) lines.clear()
                            }
                            if (choice == ListDecision.EDGE || choice == ListDecision.LIMIT) {
                                absent = !sawTarget
                                if (endMessage.isEmpty()) {
                                    endMessage = if (choice == ListDecision.EDGE) "列表未再移动" else "已达滑动上限"
                                    progress("$endMessage，等待目标出现")
                                }
                            }
                            pollDelay(cadence,loadingUntil,window.pollUntil(SystemClock.uptimeMillis()),verifying=false)
                            continue
                        }
                    }
                    var repaired: Step? = null
                    if (candidate == null && !matcher.vetoed && calibration != null && recordedReward == null && identifyPopup(labels) == null) {
                        val replacement = lastFrame?.let { bytes ->
                            try { calibration.propose(bitmap, bytes, labels) }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) { null }
                        }
                        checkRunning()
                        if (replacement != null) {
                            candidate = matcher.find(replacement, bitmap, labels)
                            repaired = replacement
                        }
                    }
                    val chosen = repair?.revised ?: repaired ?: step
                    // Checking the result below resets matcher.evidence.
                    val firstEvidence = matcher.evidence
                    if (parent!=null) check(parent.confirmsTaskTap(step,candidate,firstEvidence,labels)) {
                        "任务状态、页面标志或所在行已改变，未点击"
                    }
                    val imageHit = candidate?.positive == true && firstEvidence?.text?.isEmpty() == true
                    if (candidate != null) sawTarget = true
                    absent = !sawTarget && !loading
                    val hit = if (stableObservation?.observe(candidate?.positive, candidate?.reading?.raw ?: candidate?.page) == false) null else candidate
                    checkRunning()
                    if (SystemClock.uptimeMillis() >= window.deadline) break
                    if (hit != null) {
                        if (step.completionGuard!=null) {
                            verify(script)
                            val nowVisible=independentFrame(scriptedPackage,window.deadline)
                            try {
                                check(matcher.sameTaskEvidence(step,hit.positive,labels,bitmap,nowVisible)) {
                                    "任务页在判断时已改变，未点击或跳过"
                                }
                            } finally { nowVisible.recycle() }
                            checkRunning()
                            verify(script)
                        }
                        if (!inject || !hit.positive) return Target(hit)
                        guardPopupTap(labels,hit)
                        if (result != null) {
                            check(!matcher.arrived(result, bitmap, labels, beforeTap = true)) {
                                "点击前已存在结果标志，无法区分页面，请检查验证条件"
                            }
                        }
                        val fresh = if (step.kind == Kind.TAP && matcher.scripted && result == null)
                            capture(scriptedPackage) else independentFrame(scriptedPackage,window.deadline)
                        var sample: ByteArray? = null
                        val stable = try {
                            // Only share within this exact capture, never across frames or actions.
                            val freshLabels by lazy(LazyThreadSafetyMode.NONE) { matcher.read(fresh) }
                            val popupLines = activePopup?.let { freshLabels.also { guardPopupTap(it,hit) } }
                            if (recordedReward != null) {
                                val current = freshLabels
                                check(!current.loading() && identifyPopup(current) == recordedReward) {
                                    "录制的奖励弹窗已变化，请手动核对"
                                }
                            }
                            val masked = chosen.enhance.weighted || chosen.enhance.mask.isNotEmpty() || chosen.imageGroup != null
                            if (cursor != null) {
                                val live = freshLabels
                                !live.loading() && identifyPopup(live) == null &&
                                    matcher.find(chosen, fresh, live) == hit &&
                                    matcher.sameTarget(bitmap, fresh, hit) &&
                                    (result == null || !matcher.arrived(result, fresh, live, beforeTap = true))
                            } else if (parent!=null) {
                                val live=freshLabels
                                if (!matcher.scripted && (live.any { Safety.blocked(it.text) } ||
                                    Suggestions.privateScreen(live.map { it.text }))) throw ManualScreen()
                                val last=matcher.find(step,fresh,live)
                                check(last==hit && parent.confirmsTaskTap(step,last,matcher.evidence,live) &&
                                    identifyPopup(live)==null && noticeHeading(live,script.game)==null &&
                                    matcher.sameTarget(bitmap,fresh,hit) &&
                                    (result==null || !matcher.arrived(result,fresh,live,beforeTap=true))) {
                                    "点击前任务页或任务状态已改变，未点击"
                                }
                                checkRunning()
                                verify(script)
                                val nowVisible=independentFrame(scriptedPackage,window.deadline)
                                try {
                                    check(matcher.sameTaskEvidence(parent,true,live,fresh,nowVisible)) {
                                        "任务页在识别期间已改变，未点击"
                                    }
                                } finally { nowVisible.recycle() }
                                true
                            } else if (popupLines != null && activePopup?.learnedFrom?.isNotEmpty() == true) {
                                imageHit && !hit.approval && result != null &&
                                    matcher.find(chosen,fresh,popupLines) == hit &&
                                    !matcher.arrived(result,fresh,popupLines,beforeTap = true)
                            } else if (repair != null) {
                                // The user may have navigated after diagnosis. Never use the incident as a tap.
                                val live = freshLabels
                                imageHit && recordedReward == null && activePopup == null &&
                                    repair.find(matcher, fresh, live, store, vision) == hit
                            } else if (imageHit && !hit.approval && recordedReward == null && activePopup == null) {
                                // A moving background is expected. Re-match the actual foreground, with
                                // the original anchor and the same policy checks, in a new capture.
                                val live = freshLabels
                                val nextHit = if (!live.loading() && identifyPopup(live) == null &&
                                    (matcher.scripted || live.none { Safety.approval(it.text) })) matcher.find(chosen, fresh, live) else null
                                val secondEvidence = matcher.evidence
                                if (nextHit == null || secondEvidence?.text?.isEmpty() != true ||
                                    (result != null && matcher.arrived(result, fresh, live, beforeTap = true))) false
                                else if (nextHit != hit) {
                                    // Only the recorded point in a small, unmodified image target.
                                    // This frame never trains a mask or authorizes a second tap.
                                    collectIcon && !masked && repaired == null &&
                                        step.sameMovingIcon(hit,nextHit,firstEvidence,secondEvidence) &&
                                        motionAllowed(labels,hit) && motionAllowed(live,hit) &&
                                        matcher.samePage(bitmap,fresh,hit) && matcher.sameLabels(labels,live)
                                } else {
                                    val safe = safeIconPage(live, hit.x, hit.y) && safeIconPage(labels, hit.x, hit.y) &&
                                        (repaired == null || calibration?.confirms(fresh, hit, repaired.enhance) == true)
                                    if (safe && collectIcon) sample = lastFrame
                                    (repaired == null || safe) && (masked || matcher.sameTarget(bitmap, fresh, hit))
                                }
                            } else if (hit.approval || step.modeChange()) {
                                val live = freshLabels
                                !live.loading() && matcher.sameTarget(bitmap, fresh, hit) &&
                                    matcher.find(chosen, fresh, live) == hit &&
                                    (result == null || !matcher.arrived(result, fresh, live, beforeTap = true))
                            } else matcher.sameTarget(bitmap, fresh, hit)
                        } finally { fresh.recycle() }
                        if (stable) {
                            checkRunning()
                            verify(script)
                            if (!window.dispatchAllowed(SystemClock.uptimeMillis())) break
                            if (repaired != null && optimized != null) {
                                if (batchGuard.manualInput || batchGuard.assisted || sample == null) continue
                                val pending = optimized.reserve(store) ?: continue
                                progress("优化蒙版通过现场复核，等待点击结果")
                                checkRunning()
                                verify(script)
                                if (!window.dispatchAllowed(SystemClock.uptimeMillis())) break
                                return Target(hit,iconSample=sample,optimized=pending)
                            }
                            if (repaired != null) progress("已在新画面复核图标蒙版，等待点击结果")
                            if (step.clicks != null && useClickPolicy && !auxiliary) {
                                if (step.clicks.mode == ClickMode.RETRY && result != null)
                                    return Target(hit,bitmap.copy(Bitmap.Config.ARGB_8888,false),labels)
                                return Target(hit,iconSample=sample,calibration=repaired?.enhance)
                            }
                            if (!useClickPolicy || result == null || repaired != null || repair != null || !matcher.navigationVisible(step, hit, labels))
                                return Target(hit, iconSample = sample, calibration = repaired?.enhance)
                            return Target(hit, bitmap.copy(Bitmap.Config.ARGB_8888, false), labels)
                        }
                    }
                }
            } finally { bitmap.recycle() }
            pollDelay(cadence,loadingUntil,window.pollUntil(SystemClock.uptimeMillis()),verifying = false)
        }
        checkRunning()
        verify(script)
        check(parent==null) { "未能复核原任务，未点击，请手动核对" }
        throw Miss(if (cursor == null) "等待目标超时" else when {
            endMessage.isNotEmpty() -> "$endMessage，未找到目标"
            sawTarget -> "已找到列表项，但行内按钮缺失或目标未稳定"
            else -> "列表查找超时，可增加等待时间或减少滑动次数"
        },absent)
    }

    private fun List<Label>.loading() = any { it.score >= .70f && isLoadingLabel(it.text) }

    private suspend fun pollDelay(pace: ObservationPace, loadingUntil: Long, deadline: Long, verifying: Boolean) {
        val now = SystemClock.uptimeMillis()
        var left = pace.delayMs(vision.adaptivePoll,now < loadingUntil,deadline - now,verifying)
        while (left > 0L) {
            checkRunning()
            val part = minOf(left,120L)
            delay(part)
            left -= part
        }
    }

    /** A delayed response could arrive during recognition. Even a very small marker or a new
     * dialog on the final frame disqualifies the repeat, regardless of global similarity. */
    private fun safeToRetry(
        matcher: FrameMatcher, step: Step, result: Outcome, sent: Target, bitmap: Bitmap, labels: List<Label>,
    ): Boolean {
        if (matcher.find(step, bitmap, labels) != sent.hit) return false
        val fresh = capture()
        return try {
            if (!requireNotNull(latestStamp).follows(sent.observed)) return false
            sent.observed = latestStamp
            if (!matcher.samePage(bitmap, fresh, sent.hit)) return false
            val live = matcher.read(fresh)
            !live.loading() && matcher.sameLabels(sent.labels, live) &&
                matcher.navigationVisible(step, sent.hit, live) &&
                !matcher.arrived(result, fresh, live, beforeTap = true) &&
                matcher.find(step, fresh, live) == sent.hit
        } finally { fresh.recycle() }
    }

    private suspend fun confirm(
        script: Script, matcher: FrameMatcher, step: Step, next: Step?, result: Outcome,
        sent: Target, window: AdaptiveWait, progress: (String) -> Unit,
    ) {
        val watch = sent.watch
        val scriptedPackage = script.game.pkg.takeIf { matcher.scripted }
        val cadence = ObservationPace(window.typical)
        val checks = ObservationProgress(SystemClock.uptimeMillis())
        var loadingUntil = 0L
        progress("等待点击结果")
        while (SystemClock.uptimeMillis() < window.deadline) {
            checkRunning()
            verify(script)
            val bitmap = capture(scriptedPackage)
            try {
                val stamp = requireNotNull(latestStamp)
                if (!stamp.follows(sent.observed)) {
                    check(stamp.session == sent.observed?.session) { "虚拟屏已重建，请核对点击结果" }
                    delay(60)
                    continue
                }
                sent.observed = stamp
                val labels = matcher.read(bitmap)
                checkRunning()
                val loading = labels.loading()
                window.observe(SystemClock.uptimeMillis(),loading)?.let(progress)
                noteFrame(script,labels,result.region,loading,true)
                checks.observed(SystemClock.uptimeMillis(),loading,false,true)?.let(progress)
                val reached by lazy(LazyThreadSafetyMode.NONE) {
                    if (sent.relocation!=null) sent.relocation.arrived(bitmap,labels)
                    else if (step.modeChange()) matcher.find(step,bitmap,labels)?.positive == false
                    else matcher.arrived(result, bitmap, labels)
                }
                if (sent.relocation==null && popup(script,labels,pending=true,window=window) { rule ->
                    rule.belongsToScript(inject = false, observed = { reached })
                }) { watch.suspendRetries(); continue }
                val now = SystemClock.uptimeMillis()
                if (now >= window.deadline) break
                if (loading) {
                    watch.defer(now)
                    loadingUntil = now + 500
                } else if (now >= loadingUntil) {
                    val arrived = reached
                    if (!matcher.scripted && labels.any { Safety.approval(it.text) }) {
                        // Only a dialog already recorded at this point may be observed. No action is taken.
                        val recorded = if (arrived) next else step
                        check(recorded != null && recorded.before.isNotBlank() && recorded.kind.isTap() &&
                            matcher.find(recorded, bitmap, labels)?.approval == true) {
                            "验证时出现陌生确认弹窗，请手动处理"
                        }
                    }
                    if (arrived) sent.reachedOnce = true
                    val plan = step.clicks
                    if (plan != null && sent.optimized == null && !sent.reachedOnce && plan.needsResult && !sent.interrupted &&
                        sent.relocation == null && useClickPolicy && !auxiliary && window.dispatchAllowed(now) &&
                        plan.canRepeat(sent.clicks,now-sent.clickedAt,
                            sent.reference?.let { matcher.samePage(it,bitmap,sent.hit) } == true, true)) {
                        val found = matcher.find(step, bitmap, labels)
                        if (found?.positive == true && (plan.mode != ClickMode.RETRY || found == sent.hit)) {
                            verify(script)
                            val fresh = capture(scriptedPackage)
                            try {
                                if (!requireNotNull(latestStamp).follows(sent.observed)) {
                                    delay(60)
                                    continue
                                }
                                sent.observed = latestStamp
                                val words = matcher.read(fresh)
                                if (!words.loading() && matcher.arrived(result,fresh,words)) {
                                    sent.reachedOnce = true
                                    watch.suspendRetries()
                                } else if (!words.loading() && identifyPopup(words) == null &&
                                    (plan.mode != ClickMode.RETRY || sent.reference?.let { matcher.samePage(it,fresh,found) } == true) &&
                                    matcher.find(step,fresh,words) == found && matcher.sameTarget(bitmap,fresh,found) &&
                                    !matcher.arrived(result,fresh,words,beforeTap=true)) {
                                    checkRunning()
                                    verify(script)
                                    if (gesture(script,step,found,retryWindow=window) { sent.clicks++ }) {
                                        sent.clickedAt = SystemClock.uptimeMillis()
                                        progress("按设置点击 ${sent.clicks}/${plan.count}")
                                    }
                                }
                            } finally { fresh.recycle() }
                        }
                    }
                    val original = plan == null && !arrived && window.dispatchAllowed(now) && sent.reference != null &&
                        matcher.samePage(sent.reference, bitmap, sent.hit) &&
                        matcher.sameLabels(sent.labels, labels) && matcher.navigationVisible(step, sent.hit, labels)
                    checkRunning()
                    if (SystemClock.uptimeMillis() >= window.deadline) break
                    when (watch.inspect(now, arrived, original)) {
                        OutcomeWatch.Decision.VERIFIED -> {
                            verify(script)
                            progress("已验证结果")
                            return
                        }
                        OutcomeWatch.Decision.RETRY -> {
                            if (!window.dispatchAllowed(SystemClock.uptimeMillis()) ||
                                !safeToRetry(matcher, step, result, sent, bitmap, labels)) {
                                watch.suspendRetries()
                            } else {
                                verify(script)
                                checkRunning()
                                if (!window.dispatchAllowed(SystemClock.uptimeMillis())) {
                                    watch.suspendRetries()
                                    continue
                                }
                                progress("原页面未响应，重试 ${watch.retries + 1}/${OutcomeWatch.MAX_RETRIES}")
                                if (gesture(script, step, sent.hit, retryWindow=window))
                                    watch.retried(SystemClock.uptimeMillis())
                                else watch.suspendRetries()
                            }
                        }
                        OutcomeWatch.Decision.WAIT -> Unit
                    }
                }
            } finally { bitmap.recycle() }
            pollDelay(cadence,loadingUntil,window.pollUntil(SystemClock.uptimeMillis()),verifying = true)
        }
        throw Miss(if (step.modeChange()) "未确认切到自动，请核对开关后继续，不会重复点击"
            else "等待点击结果超时，继续时只检查结果")
    }

    private fun verify(script: Script) {
        if (!device.valid(script.game.pkg)) throw GameLeftScreen()
    }

    private var latestStamp: FrameStamp? = null

    private suspend fun independentFrame(pkg: String?, deadline: Long): Bitmap {
        val prior = latestStamp
        while (SystemClock.uptimeMillis() < deadline) {
            checkRunning()
            val next = capture(pkg)
            val current = requireNotNull(latestStamp)
            if (current.follows(prior)) return next
            next.recycle()
            check(current.session == prior?.session) { "虚拟屏已重建，请重新核对画面" }
            delay(50)
        }
        throw Miss("目标复核超时，未取得独立画面")
    }

    private fun capture(scriptedPackage: String? = null): android.graphics.Bitmap {
        val sample = device.sample(scriptedPackage.orEmpty()) ?: error("没有可用画面，请检查游戏")
        latestStamp = sample.stamp
        val frame = sample.bytes
        val data = if (sample.localOnly || frame.isEmpty()) {
            // SDK frames are for local matching only. Never retain them for diagnostics or learning.
            lastFrame = null
            timeline.clear()
            if (scriptedPackage == null || auxiliary) throw ManualScreen()
            frame.takeIf { it.isNotEmpty() } ?: throw ManualScreen()
        } else {
            if (lastFrame != null && !frame.contentEquals(lastFrame)) revisions++
            lastFrame = frame
            frame
        }
        framesRead++
        return BitmapFactory.decodeByteArray(data, 0, data.size) ?: error("画面解码失败")
    }

    private suspend fun gesture(script: Script, step: Step, hit: Hit,
                                retryWindow: AdaptiveWait? = null, searchSwipe: Boolean = false,
                                dispatch: () -> Unit = {}): Boolean {
        // Retire the prior boundary before a DOWN can reach the device, including popup helpers.
        journal?.invalidate()
        val trace = if (step.kind == Kind.SWIPE || step.kind == Kind.TRACE || step.kind == Kind.LONG_PRESS) {
            step.events
        } else emptyList()
        val events = trace.ifEmpty {
            val hold = if (step.kind == Kind.LONG_PRESS) step.durationMs else 62L
            listOf(Point(0, hit.x, hit.y, 0, 0), Point(1, hit.x, hit.y, 0, hold))
        }
        val start = SystemClock.uptimeMillis()
        var nextCheck = start + 200
        var complete = false
        try {
            var first = true
            for (event in events) {
                while (true) {
                    checkRunning()
                    val now = SystemClock.uptimeMillis()
                    if (now >= nextCheck) {
                        verify(script)
                        nextCheck = now + 200
                    }
                    val remaining = start + event.atMs - now
                    if (remaining <= 0) break
                    delay(minOf(remaining, 20))
                }
                checkRunning()
                if (first) {
                    // Progress callbacks, journal writes and the first event delay can cross the boundary.
                    // After DOWN, always finish the gesture or release the contact normally.
                    if (retryWindow != null && !retryWindow.dispatchAllowed(SystemClock.uptimeMillis())) {
                        complete = true
                        return false
                    }
                    // Check once at the point of dispatch. Never split a gesture
                    // that is already in flight when the game's day changes.
                    if (batchGuard.currentGameDay?.invoke() == false)
                        throw Finished("已停止 · 游戏已跨刷新时间，请核对新的未完成任务")
                    checkRunning()
                    if (!searchSwipe) debug?.dispatch()
                    dispatch()
                    batchGuard.attemptedInput = true
                    if (!auxiliary && !searchSwipe && !step.navigationTarget()) submittedInRound = true
                    first = false
                }
                check(device.touch(event.action, event.x, event.y, event.contact)) { "触控发送失败" }
                if (!auxiliary && event.action == 0) timeline.sent(SystemClock.uptimeMillis(),currentStep,event.x,event.y)
            }
            complete = true
            return true
        } finally {
            if (!complete) release()
        }
    }

    private fun release() { runCatching { device.touch(3, 0, 0, 0) } }

    private fun checkBudget() {
        val limit = budget ?: return
        if (!limit.expired(SystemClock.elapsedRealtime())) return
        lastFailure = "脚本已达 ${limit.minutes} 分钟时限"
        // A previous recovery screenshot is not evidence about this interruption.
        failureImage = ""
        throw Finished("已停止 · $lastFailure")
    }

    private suspend fun checkRunning() {
        coroutineContext.ensureActive()
        when (gate.state) {
            State.RUNNING -> checkBudget()
            State.STOPPED -> throw Finished("已停止")
            State.PAUSING, State.PAUSED -> throw Interrupted()
        }
    }

    private suspend fun awaitRunning(sent: Target? = null) {
        coroutineContext.ensureActive()
        while (true) {
            val pausedAt = if (budget != null && gate.state == State.PAUSED) SystemClock.elapsedRealtime() else null
            val command = gate.awaitCommand()
            if (pausedAt != null) budget?.excludePause(pausedAt,SystemClock.elapsedRealtime())
            when (command) {
                State.RUNNING -> {
                    checkBudget()
                    debug?.consume()?.let { throw DebugChange(it) }
                    return
                }
                State.STOPPED -> throw Finished("已停止")
                State.PAUSING -> {
                    sent?.interrupted = true
                    sent?.iconSample = null
                    sent?.watch?.suspendRetries()
                    release()
                    gate.acknowledged(State.PAUSING)
                }
                State.PAUSED -> Unit
            }
        }
    }

    private suspend fun waitWhileRunning(ms: Long, report: ((Long) -> Unit)? = null) {
        var left = ms
        var nextReport = ms
        while (left > 0) {
            awaitRunning()
            if (ms >= 5_000 && left <= nextReport) {
                report?.invoke(left)
                nextReport = left - 5_000
            }
            val part = minOf(left, 60)
            delay(part)
            left -= part
        }
        awaitRunning()
    }
}
