package com.konpaku.autoapp.data

import java.io.File
import java.io.FileOutputStream
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class GameDay(
    val zone: String = "",
    val resetHour: Int = 0,
    val skipGameOnError: Boolean = false,
    val deferFromHome: Boolean = false,
) {
    init {
        require(resetHour in 0..23)
        if (zone.isNotEmpty()) ZoneId.of(zone)
    }

    fun dateAt(instant: Instant): LocalDate {
        val clock = instant.atZone(if (zone.isEmpty()) ZoneId.systemDefault() else ZoneId.of(zone))
        // Use the actual reset instant on this calendar date, including DST gaps and overlaps.
        val day = clock.toLocalDate()
        val reset = day.atTime(resetHour, 0).atZone(clock.zone).toInstant()
        return if (instant < reset) day.minusDays(1) else day
    }
}

@Serializable
enum class TaskState { PENDING, RUNNING, VERIFIED, FAILED, REVIEW, SKIPPED }

@Serializable
data class TaskRecord(
    val runId: String,
    val date: String,
    val pkg: String,
    val gameName: String,
    val planId: String,
    val planName: String,
    val partId: String,
    val scriptId: String,
    val scriptName: String,
    val rounds: Int,
    val state: TaskState,
    val startedAt: Long,
    val updatedAt: Long,
    val step: Int = 0,
    val reason: String = "",
    val failureImage: String = "",
    val detail: TaskDetail = TaskDetail.UNKNOWN,
    val optionalSteps: Int = 0,
    val branchAction: BranchAction = BranchAction.CONTINUE,
    val retryAt: Long = 0L,
    val completedRounds: Int = 0,
    val slotVersion: String = "",
    val positionArguments: Map<String,String> = emptyMap(),
    // 9.0 saved only explicit overrides. Null distinguishes an older record from a
    // verified script without parameters. Raw overrides are still needed by checkpoints.
    val effectiveInputs: Map<String,String>? = null,
) {
    val isLaunch get() = partId == LAUNCH
    internal fun sameTask(other: TaskRecord) = pkg == other.pkg && date == other.date &&
        planId == other.planId && partId == other.partId && scriptId == other.scriptId &&
        if (effectiveInputs != null && other.effectiveInputs != null) effectiveInputs == other.effectiveInputs
        else positionArguments == other.positionArguments
}

private const val LAUNCH = "@launch"
internal const val TASK_HISTORY_LIMIT = 500

/** Changing the count on an existing slot neither authorizes replay nor proves the new
 * requirement. Project a review for the current plan without rewriting the execution history. */
private fun TaskRecord.forRequestedRounds(requested: Int): TaskRecord {
    if (rounds == requested || isLaunch ||
        (state != TaskState.VERIFIED && state != TaskState.REVIEW && completedRounds == 0)) return this
    val detail = if (state == TaskState.REVIEW && reason.isNotBlank()) "。$reason" else ""
    return copy(rounds = requested, state = TaskState.REVIEW, completedRounds = 0,
        reason = "重复次数已从 $rounds 次改为 $requested 次，请核实是否已完成新要求。允许重试将完整执行 $requested 次$detail")
}

private fun TaskRecord.reviewLegacy(values:Map<String,String>) = copy(
    state=TaskState.REVIEW, effectiveInputs=values,
    reason="旧记录未保存全部默认值，无法确认目标是否相同。请核实本次参数和进度")

private fun TaskRecord.forTarget(part:FlowPart?, source:Script?, values:Map<String,String>?): TaskRecord? {
    if (source == null || values == null) return takeIf { positionArguments == part?.arguments.orEmpty() }
    if (effectiveInputs != null) return takeIf { effectiveInputs == values }
    // Old slots omitted default values. Explicit values establish a mismatch without guessing defaults.
    val inferred = source.effectiveArguments(positionArguments)
    if (positionArguments.keys.any { it !in values || inferred[it] != values[it] }) return null
    if (positionArguments.keys == values.keys) return this
    val known = runCatching {
        val old = part?.copy(arguments=positionArguments,repeatCount=rounds)
        compatibleVersion(old,if (old != null && source.runtimeSlot.isEmpty()) old.bind(source) else source)
    }.getOrDefault(false)
    if (known) return takeIf { inferred == values }
    // A failed preparation did not dispatch any input.
    if (state in setOf(TaskState.PENDING,TaskState.FAILED) && completedRounds == 0)
        return takeIf { positionArguments == part?.arguments.orEmpty() }
    return reviewLegacy(values)
}

enum class BatchMode { ALL, REMAINING, FAILED }

data class BatchItem(val part: FlowPart?, val script: Script, val rounds: Int)
data class BatchRun(
    val plan: FlowPlan,
    val date: LocalDate,
    val items: List<BatchItem>,
    val skipGameOnError: Boolean = false,
    val runId: String = UUID.randomUUID().toString(),
    val mode: BatchMode = BatchMode.ALL,
    val skipped: List<TaskRecord> = emptyList(),
    val deferFromHome: Boolean = false,
    val wakes: List<BranchWake> = emptyList(),
    // Dependencies already verified today might not have an item in this run.
    internal val sources: Map<String,Script> = emptyMap(),
) {
    val queue get() = items.map { it.script to it.rounds }
}

@Serializable
data class LedgerSnapshot(
    val version: Int = 1,
    val order: List<String> = emptyList(),
    val selected: Set<String> = emptySet(),
    val settings: Map<String, GameDay> = emptyMap(),
    val records: List<TaskRecord> = emptyList(),
    val history: List<TaskRecord> = emptyList(),
    val checkpoint: QueueCheckpoint? = null,
) {
    fun setting(game: Game) = settings[game.pkg] ?: GameDay()

    fun ordered(plans: List<FlowPlan>): List<FlowPlan> {
        val positions = order.withIndex().associate { it.value to it.index }
        return plans.sortedBy { positions[it.id] ?: Int.MAX_VALUE }
    }

    fun record(plan: FlowPlan, day: LocalDate, part: FlowPart?, script:Script? = null): TaskRecord? {
        val id = part?.id ?: LAUNCH
        val scriptId = part?.scriptId ?: plan.launchId
        val date = day.toString()
        val start = part?.periodStart(day)?.toString() ?: date
        val overrides = part?.arguments.orEmpty()
        val effective = script?.let { runCatching { it.effectiveArguments(overrides) }.getOrNull() }
        val scope = records.filter { it.pkg == plan.game.pkg && it.planId == plan.id &&
            it.partId == id && it.scriptId == scriptId && it.date >= start && it.date <= date }
        // Unconfirmed touches belong to their original target. Never relabel them as a new job.
        val pending = scope.lastOrNull { it.state == TaskState.REVIEW || it.state == TaskState.RUNNING }
        if (pending != null && (pending.effectiveInputs != null && effective != null &&
                pending.effectiveInputs != effective || pending.positionArguments != overrides)) return pending
        val latest = pending ?: scope.asReversed().mapNotNull { it.forTarget(part,script,effective) }
            .maxByOrNull { it.date } ?: return null
        return latest.forRequestedRounds(part?.repeatCount ?: 1)
    }

    internal fun prepare(
        plans: List<FlowPlan>, scripts: List<Script>, mode: BatchMode, instant: Instant,
        wakes: List<BranchWake> = emptyList(),
    ): List<BatchRun> {
        val byId = scripts.associateBy { it.id }
        val runId = UUID.randomUUID().toString()
        val skipped = mutableListOf<TaskRecord>()
        // One unresolved game must never block an independent game in the serial queue.
        val blockedGames = if (mode != BatchMode.REMAINING) emptySet() else plans.filter { plan ->
            val day = setting(plan.game).dateAt(instant)
            val parts = plan.todaysParts(day)
            parts.isNotEmpty() && ((plan.launchId.isNotBlank() && record(plan,day,null,byId[plan.launchId])?.state==TaskState.REVIEW) ||
                parts.any { record(plan,day,it,byId[it.scriptId])?.state == TaskState.REVIEW })
        }.map { it.game.pkg }.toSet()
        val independent = plans.filterNot { it.game.pkg in blockedGames }
        val runs = independent.ifEmpty { plans }.mapNotNull { plan ->
            val calendar = setting(plan.game)
            val date = calendar.dateAt(instant)
            val parts = plan.todaysParts(date)
            if (wakes.isNotEmpty() && (plan.game.pkg in blockedGames ||
                wakes.none { it.plan == plan.id && it.date == date.toString() })) return@mapNotNull null
            if (parts.isEmpty()) return@mapNotNull null
            plan.problem(scripts,date)?.let { error("「${plan.name}」$it") }
            require(plan.parts.none { it.id == LAUNCH || it.id.isBlank() }) { "流程位置编号无效，请重新添加" }
            fun prior(part: FlowPart?): TaskRecord? = record(plan, date, part, byId[part?.scriptId ?: plan.launchId])?.also {
                check(it.state != TaskState.REVIEW && it.state != TaskState.RUNNING) {
                    "请先在托管页核实「${it.gameName} · ${it.scriptName}」的结果"
                }
            }
            val launchRecord = if (plan.launchId.isNotEmpty()) prior(null) else null
            if (mode == BatchMode.REMAINING && launchRecord?.deferredFor(date,instant) == true) return@mapNotNull null
            val startupFailed = launchRecord?.state == TaskState.FAILED
            val rechecks = wakes.filter { wake ->
                val slot = parts.singleOrNull { it.id == wake.part }
                val target = if (slot == null) launchRecord else prior(slot)
                wake.at <= instant.toEpochMilli() && wake.matches(plan,slot,target,date) &&
                    (target?.slotVersion.isNullOrBlank() ||
                        target.compatibleVersion(slot,slot?.bind(byId.getValue(slot.scriptId)) ?: byId.getValue(plan.launchId)))
            }
            val followers = rechecks.flatMap { wake ->
                wake.followers.filter { child ->
                    child in parts && wake.followerVersions[child.id] ==
                        taskVersion(child,child.bind(byId.getValue(child.scriptId)))
                }
            }.toSet()
            val possible = mutableSetOf<String>()
            val items = parts.mapNotNull select@ { part ->
                val previous = prior(part)
                // In failed-only mode we must never silently add a pending prerequisite.
                // With no verified or scheduled parent, do not launch this game for a blocked child.
                if (part.requiresId.isNotEmpty() && part.requiresId !in possible) return@select null
                val include = when (mode) {
                    BatchMode.ALL -> true
                    BatchMode.REMAINING -> previous?.state != TaskState.VERIFIED &&
                        previous?.deferredFor(date,instant) != true && (wakes.isEmpty() ||
                            rechecks.any { it.part == part.id } || part in followers &&
                            (previous == null || previous.updatedAt <= rechecks.minOf { it.at }))
                    BatchMode.FAILED -> previous?.state == TaskState.FAILED
                }
                if (include || previous?.state == TaskState.VERIFIED) possible += part.id
                if (wakes.isEmpty() && !include && previous?.state == TaskState.VERIFIED) {
                    // Attribute the skip to this batch day, leaving the original verified event intact.
                    skipped += previous.copy(date = date.toString())
                }
                if (include) BatchItem(part, part.bind(byId.getValue(part.scriptId)), part.repeatCount) else null
            }
            // Retrying a failed launch by itself does not opt in tasks that never ran.
            if (items.isEmpty() && !(mode == BatchMode.FAILED && startupFailed)) return@mapNotNull null
            val launching = if (plan.launchId.isEmpty()) emptyList()
                else listOf(BatchItem(null, byId.getValue(plan.launchId), 1))
            BatchRun(plan, date, launching + items, calendar.skipGameOnError, runId, mode,
                deferFromHome = calendar.deferFromHome,wakes = wakes,sources=byId)
        }
        // A fully verified game must not start simply to mark its tasks as skipped.
        return if (runs.isEmpty() || skipped.isEmpty()) runs
            else listOf(runs.first().copy(skipped = skipped)) + runs.drop(1)
    }
}

/**
 * A single writer commits the last known state and bounded run history together. Never infer
 * completion from a process death or continue a previously running operation automatically.
 */
class DailyLedger(private val root: File, private val clock: () -> Instant = { Instant.now() }) {
    private val file = File(root, "tasks.json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val data = MutableStateFlow(LedgerSnapshot())
    val snapshot: StateFlow<LedgerSnapshot> = data.asStateFlow()
    private var readable = true

    init {
        if (file.exists()) {
            try {
                val stored = json.decodeFromString<LedgerSnapshot>(file.readText())
                require(stored.version == 1)
                val now = clock().toEpochMilli()
                fun recover(r: TaskRecord) = if (r.state != TaskState.RUNNING) r else r.copy(
                    state = TaskState.REVIEW, reason = "上次执行意外中断，请核对游戏内结果", updatedAt = now)
                // Close the report, never restart automatically. The separate checkpoint
                // remembers which positions were actually pending for an explicit recovery.
                val restored = stored.copy(records = stored.records.map(::recover), history = stored.history.map {
                    if (it.state == TaskState.PENDING) it.copy(state=TaskState.SKIPPED,
                        reason="上次执行中断，尚未运行", updatedAt=now) else recover(it)
                })
                data.value = restored
                if (stored != restored) commit(restored)
            } catch (_: Exception) {
                // Do not replace unreadable completion data with an empty "run everything" state.
                readable = false
            }
        }
    }

    private fun checkReadable() = check(readable) { "执行记录无法读取，为避免重复操作已暂停托管" }

    private fun commit(snapshot: LedgerSnapshot) {
        checkReadable()
        root.mkdirs()
        val temp = File.createTempFile("ledger", ".tmp", root)
        try {
            FileOutputStream(temp).use { out ->
                out.write(json.encodeToString(snapshot).toByteArray())
                out.fd.sync()
            }
            // Windows host tests can briefly lose delete sharing on a just-closed file.
            // Never unlink the last good ledger, or delay a failure on Android.
            var attempts = 0
            while (true) {
                try {
                    Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    break
                } catch (e: AccessDeniedException) {
                    if (File.separatorChar != '\\' || attempts == 4) throw e
                    Thread.sleep(10L shl attempts++)
                }
            }
            data.value = snapshot
        } finally {
            temp.delete()
        }
    }

    @Synchronized fun configure(order: List<String>, selected: Set<String>) {
        require(order.distinct() == order && order.containsAll(selected))
        commit(data.value.copy(order = order.toList(), selected = selected.toSet()))
    }

    @Synchronized fun setDay(game: Game, setting: GameDay) {
        commit(data.value.copy(settings = data.value.settings + (game.pkg to setting)))
    }

    /** A restore may append preferences but must never import execution/completion records. */
    @Synchronized internal fun appendPreferences(
        order: List<String>, selected: Set<String>, settings: Map<String,GameDay>, finish: () -> Unit,
    ) {
        val old = data.value
        val next = old.copy(order = order, selected = old.selected + selected, settings = settings + old.settings)
        commit(next)
        try { finish() } catch (failure: Throwable) {
            data.value = old
            throw failure
        }
    }

    fun dateFor(game: Game): LocalDate = data.value.setting(game).dateAt(clock())

    fun planBatch(flows: List<FlowPlan>, scripts: List<Script>, mode: BatchMode,
                  wakes: List<BranchWake> = emptyList()): List<BatchRun> {
        checkReadable()
        val state = data.value
        return state.prepare(state.ordered(flows).filter { it.id in state.selected }, scripts, mode, clock(),wakes)
    }

    /** A manual direct flow deliberately runs every eligible task, even when already verified. */
    fun forPlan(plan: FlowPlan, scripts: List<Script>): BatchRun {
        checkReadable()
        return data.value.prepare(listOf(plan), scripts, BatchMode.ALL, clock()).singleOrNull()
            ?: BatchRun(plan, dateFor(plan.game), emptyList())
    }

    fun validate(runs: List<BatchRun>, flows: List<FlowPlan>, scripts: List<Script>, managed: Boolean = false) {
        checkReadable()
        val state = data.value
        val now = clock()
        require(runs.isNotEmpty() && runs.distinctBy { it.plan.id }.size == runs.size) { "没有可执行的流程" }
        if (managed) {
            val planned = state.prepare(state.ordered(flows).filter { it.id in state.selected }, scripts,
                runs.first().mode, now,runs.first().wakes)
            check(planned.map { it.plan.id } == runs.map { it.plan.id }) { "勾选的游戏或顺序已变化，请重新开始" }
        }
        runs.forEach { run ->
            val current = flows.singleOrNull { it.id == run.plan.id }
            check(current == run.plan) { "流程已修改，请重新开始" }
            val recalculated = state.prepare(listOf(run.plan), scripts, run.mode, now,run.wakes).singleOrNull()
            check(recalculated != null && recalculated.items == run.items && recalculated.date == run.date &&
                recalculated.skipGameOnError == run.skipGameOnError && recalculated.deferFromHome == run.deferFromHome) {
                "日期或任务已变化，请重新开始"
            }
        }
    }

    private fun task(run: BatchRun, index: Int, state: TaskState, now: Long): TaskRecord {
        val item = run.items[index]
        val plan = run.plan
        return TaskRecord(run.runId, run.date.toString(), plan.game.pkg, plan.game.name, plan.id, plan.name,
            item.part?.id ?: LAUNCH, item.script.id, item.script.name, item.rounds, state, now, now,
            positionArguments = item.part?.arguments.orEmpty(),
            effectiveInputs = item.script.effectiveArguments(item.part?.arguments.orEmpty()))
    }

    private fun updatedHistory(old: List<TaskRecord>, record: TaskRecord) =
        (old.filterNot { it.runId == record.runId && it.sameTask(record) } + record).takeLast(TASK_HISTORY_LIMIT)

    @Synchronized internal fun recoverQueue(
        flows: List<FlowPlan>, scripts: List<Script>, version: (String) -> Long,
        read: (Script) -> com.konpaku.autoapp.engine.VerifiedProgress?,
    ): QueueRecovery {
        checkReadable()
        return data.value.reconstruct(flows,scripts,clock(),version,read)
    }

    @Synchronized internal fun forgetQueue(expected: QueueCheckpoint) {
        check(data.value.checkpoint == expected) { "托管断点已改变" }
        commit(data.value.copy(checkpoint = null))
    }

    /** Re-check the entire preview and rotate its token in the same durable commit. */
    @Synchronized internal fun beginManaged(
        runs: List<BatchRun>, flows: List<FlowPlan>, scripts: List<Script>,
        version: (String) -> Long, resume: QueueRecovery?,
        read: (Script) -> com.konpaku.autoapp.engine.VerifiedProgress?,
    ) {
        checkReadable()
        if (resume == null) validate(runs,flows,scripts,true)
        else {
            check(!resume.blocked && (!resume.restartRound || resume.canRepeatRound) &&
                resume.runs == runs && data.value.reconstruct(flows,scripts,clock(),version,read,runs.first().runId) ==
                resume.copy(acceptChanges=false,restartRound=false)) {
                "断点或执行记录已改变，请重新预览"
            }
        }
        val frozen=data.value.freezeQueue(runs,scripts,version)
        beginBatch(runs,frozen.copy(previouslyCompleted=resume?.completed.orEmpty()))
    }

    @Synchronized fun beginBatch(runs: List<BatchRun>) =
        beginBatch(runs,data.value.checkpoint?.afterManualFlow(runs))

    private fun beginBatch(runs: List<BatchRun>, checkpoint: QueueCheckpoint?) {
        checkReadable()
        val now = clock().toEpochMilli()
        var history = data.value.history
        for (run in runs) {
            for (previous in run.skipped) {
                val entry = previous.copy(runId = run.runId, state = TaskState.SKIPPED, reason = "本周期已验证",
                    startedAt = now, updatedAt = now, failureImage = "", step = 0)
                history = updatedHistory(history, entry)
            }
            for (i in run.items.indices) {
                val scheduled = task(run, i, TaskState.PENDING, now)
                history = updatedHistory(history, scheduled)
            }
        }
        commit(data.value.copy(history = history, checkpoint = checkpoint))
    }

    /** Close only the report entries. Untouched tasks stay available for a subsequent run. */
    @Synchronized fun closePending(runs: List<BatchRun>, reason: String, retainQueue: Boolean = false) {
        if (runs.isEmpty()) return
        val keys = runs.map { it.runId to it.plan.id }.toSet()
        val old = data.value
        val now = clock().toEpochMilli()
        val history = old.history.map { item ->
            if ((item.runId to item.planId) in keys && item.state == TaskState.PENDING)
                item.copy(state = TaskState.SKIPPED, reason = reason, startedAt = now, updatedAt = now)
            else item
        }
        val checkpoint = if (retainQueue) old.checkpoint else
            runs.fold(old.checkpoint) { q, run -> q?.retire(run.runId,run.plan.id) }
        if (history != old.history || checkpoint != old.checkpoint)
            commit(old.copy(history = history,checkpoint = checkpoint))
    }

    @Synchronized fun mark(
        run: BatchRun, index: Int, state: TaskState, reason: String = "", step: Int = 0, failureImage: String = "",
        lookupOnly: Boolean = false, detail: TaskDetail = TaskDetail.UNKNOWN, optionalSteps: Int = 0,
        resumed: TaskRecord? = null, branch: BranchReport? = null,
    ) {
        checkReadable()
        val now = clock().toEpochMilli()
        val record = task(run, index, state, now)
        val old = data.value
        val slot=run.items[index]
        val prior = old.record(run.plan,run.date,slot.part,run.sources[slot.script.id] ?: slot.script)
        val version=taskVersion(slot.part,slot.script)
        val continued=if (state==TaskState.RUNNING && run.mode!=BatchMode.ALL &&
            prior != null && prior.state in setOf(TaskState.SKIPPED,TaskState.FAILED) &&
            prior.completedRounds>0 && resumed==null) {
            check(prior.compatibleVersion(slot.part,slot.script) && prior.rounds==slot.rounds && prior.completedRounds<slot.rounds) {
                "上次已有部分轮次完成，任务已修改，请核实后重新安排"
            }
            prior.completedRounds
        } else 0
        if (state == TaskState.RUNNING) {
            if (resumed != null) {
                check(index == 0 && prior != null && prior == resumed && prior.state == TaskState.REVIEW && !prior.isLaunch &&
                    prior.rounds == record.rounds && prior.positionArguments == record.positionArguments && old.checkpoint?.runId == run.runId) { "托管断点已改变" }
            } else check(prior?.state != TaskState.REVIEW) { "该任务上次的结果未确认" }
            check(prior?.state != TaskState.RUNNING || prior.runId == run.runId) { "该任务正在运行" }
        }
        val current = prior?.takeIf { it.runId == run.runId && it.sameTask(record) }
        val deadline = branch?.exit?.takeIf { it.action == BranchAction.DELAY }?.let {
            val at = Instant.ofEpochMilli(now).plusSeconds(60L*it.minutes)
            if (old.setting(run.plan.game).dateAt(at) == run.date) at.toEpochMilli() else 0L
        } ?: 0L
        val action = branch?.exit?.action ?: BranchAction.CONTINUE
        val event = record.copy(
            branchAction = if (action == BranchAction.DELAY && deadline == 0L) BranchAction.TODAY else action,
            retryAt = deadline,
            detail = detail, optionalSteps = optionalSteps.coerceAtLeast(0),
            startedAt = current?.startedAt ?: now,
            slotVersion=version,
            completedRounds = if (state == TaskState.VERIFIED && branch==null) record.rounds
                else current?.completedRounds ?: resumed?.completedRounds ?: continued,
            step = if (step > 0) step else current?.step ?: 0,
            reason = ((if (action == BranchAction.DELAY && deadline == 0L) "已跨刷新时间，本日不补跑 · " else "") +
                reason.lineSequence().first()).take(200),
            failureImage = failureImage.takeIf { it.matches(Regex("[a-zA-Z0-9_-]+\\.(png|jpg)")) }.orEmpty(),
        )
        // Keep this and recent game days intact even for unusually long batches. The report
        // history has a size limit, but dropping a verified task here could cause a duplicate.
        val cutoff = run.date.minusDays(14).toString()
        val preparationFailed = state == TaskState.FAILED && current?.state != TaskState.RUNNING
        val records = when {
            preparationFailed && prior != null && (prior.completedRounds > 0 ||
                prior.state in setOf(TaskState.VERIFIED,TaskState.REVIEW,TaskState.RUNNING)) -> old.records
            state == TaskState.SKIPPED && current?.state == TaskState.RUNNING ->
                // The player may prove it only looked for an optional target. An interrupted
                // attempt with unknown dispatch state still requires manual review.
                old.records.map { if (it != current) it else if (lookupOnly) event else event.copy(state = TaskState.REVIEW) }
            state == TaskState.SKIPPED -> old.records
            else -> old.records.filter { it.date >= cutoff && !it.sameTask(event) } + event
        }
        var history = old.history
        if (run.skipped.isNotEmpty() && history.none { it.runId == run.runId }) {
            for (skip in run.skipped) {
                history = updatedHistory(history, skip.copy(runId = run.runId, state = TaskState.SKIPPED,
                    startedAt = now, updatedAt = now, reason = "本周期已验证", failureImage = "", step = 0))
            }
        }
        // A launch failure reported before RUNNING is a preparation failure. No
        // script was started. Keep the head unless the caller skips this game.
        val retire = state == TaskState.VERIFIED || (state == TaskState.FAILED && !preparationFailed) ||
            (state == TaskState.SKIPPED && (current?.state != TaskState.RUNNING || lookupOnly))
        val checkpoint = if (retire) old.checkpoint?.retire(run.runId,record.planId,record.partId) else old.checkpoint
        commit(old.copy(records = records, history = updatedHistory(history, event),checkpoint = checkpoint))
    }

    /** Persist only a contiguous prefix of confirmed rounds. The next round remains unresolved. */
    @Synchronized internal fun verifiedRound(run:BatchRun,index:Int,round:Int) {
        val old=data.value
        val current=old.record(run.plan,run.date,run.items[index].part,run.items[index].script) ?: return
        if (current.runId != run.runId || current.state != TaskState.RUNNING ||
            round !in 1 until current.rounds || round != current.completedRounds+1) return
        val updated=current.copy(completedRounds=round,updatedAt=clock().toEpochMilli())
        commit(old.copy(records=old.records.map { if (it==current) updated else it },
            history=updatedHistory(old.history,updated)))
    }

    @Synchronized fun updateStep(run: BatchRun, index: Int, step: Int, reason: String = "") {
        val current = data.value.record(run.plan, run.date, run.items[index].part,run.items[index].script)
        if (current?.runId != run.runId || current.state != TaskState.RUNNING) return
        if (current.step != step || current.reason != reason) mark(run, index, TaskState.RUNNING, reason, step)
    }

    fun finish(run: BatchRun, index: Int, verified: Boolean, reason: String = "", step: Int = 0, failureImage: String = "") =
        mark(run, index, if (verified) TaskState.VERIFIED else TaskState.REVIEW, reason, step, failureImage)

    @Synchronized fun resolve(record: TaskRecord, done: Boolean) {
        val old = data.value
        val stored = old.records.lastOrNull { it.sameTask(record) }
        // A projected review must still correspond exactly to the last persisted attempt.
        val preview = stored?.forRequestedRounds(record.rounds)
        val projected = if (stored != null && stored.effectiveInputs == null && record.effectiveInputs != null &&
            stored.state !in setOf(TaskState.RUNNING,TaskState.REVIEW))
                stored.reviewLegacy(record.effectiveInputs).forRequestedRounds(record.rounds) else preview
        require(record.state == TaskState.REVIEW && record.rounds in 1..99 &&
            projected == record) { "记录已改变，请重新查看" }
        val resolution = record.copy(
            detail = if (done) TaskDetail.ASSISTED else TaskDetail.UNKNOWN,
            completedRounds = if (done) record.rounds else 0,
            state = if (done) TaskState.VERIFIED else TaskState.PENDING,
            reason = if (done) "用户已核实完成" else "用户确认可再次执行",
            updatedAt = clock().toEpochMilli(), failureImage = "",
        )
        // Preserve the original interrupted attempt in history and its optional diagnosis.
        val checkpoint = if (done) old.checkpoint?.retire(record.runId,record.planId,record.partId) else old.checkpoint
        commit(old.copy(records = old.records.map { if (it == stored) resolution else it },checkpoint = checkpoint))
    }
}
