package com.konpaku.autoapp.ui

import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.VerifiedProgress
import java.time.Instant

internal data class RecordingTodo(val script: Script, val count: Int, val first: String)

internal fun recordingTodos(scripts: List<Script>) = scripts.mapNotNull { script ->
    val rows = script.deferredReviews()
    rows.firstOrNull()?.let { RecordingTodo(script, rows.size, it.path + " · " + it.hint.detail) }
}

/** The quick action launches a single script and must never consume a managed queue or a checkpoint. */
internal data class QuickWork(
    val scripts: List<Script>,
    val todos: List<RecordingTodo>,
    val incident: TaskRecord?,
    val checkpoint: Pair<Script, VerifiedProgress>?,
    val ledger: LedgerSnapshot,
    val flows: List<FlowPlan>,
) {
    fun choose(saved: String?): Script? = if (saved == null) scripts.singleOrNull()
        else scripts.singleOrNull { it.quickKey() == saved }

    fun singleRun(script: Script, now: Instant = Instant.now()): Boolean {
        if (script !in scripts || checkpoint != null || ledger.checkpoint != null ||
            todos.any { it.script == script }) return false
        val date = ledger.setting(script.game).dateAt(now)
        // Older failures remain inspectable. Only a live task or an unresolved current period
        // should divert a new run, including a weekly period or a changed repeat count.
        if (ledger.records.any { it.pkg == script.game.pkg && it.scriptId == script.id &&
            (it.state == TaskState.RUNNING || it.state == TaskState.REVIEW && it.date == date.toString()) })
            return false
        return flows.none { plan ->
            plan.game.pkg == script.game.pkg && plan.parts.any { part ->
                part.scriptId == script.id && ledger.record(plan,date,part,script)?.state == TaskState.REVIEW
            }
        }
    }
}

/** Bind by game and ID. A deleted shortcut must not silently become a different daily. */
internal fun Script.quickKey() = "${game.pkg}/${game.width}x${game.height}@${game.dpi}/$id"

internal fun quickWork(
    games: List<Game>, scripts: List<Script>, flows: List<FlowPlan>, ledger: LedgerSnapshot,
    incidents: List<TaskRecord>, checkpoint: Pair<Script, VerifiedProgress>?,
    helpers: (Game) -> GameAssist?,
): QuickWork {
    val available = scripts.filter { script ->
        val game = games.singleOrNull { it.compatibleWith(script.game) } ?: return@filter false
        val assist = helpers(game) ?: return@filter false
        !script.shared && script.steps.any { it.enabled } &&
            script.id != assist.returnId && assist.popups.none { it.scriptId == script.id } &&
            flows.none { it.launchId == script.id && it.game.pkg == game.pkg }
    }
    val issue = Reports.group(ledger.history,incidents).asSequence().flatMap { it.items.asSequence() }
        .filter { it.needsAttention }.maxByOrNull { it.updatedAt }
    return QuickWork(available,recordingTodos(scripts),issue,checkpoint,ledger,flows)
}

internal fun Store.loadQuickWork(
    games: List<Game>, scripts: List<Script>, flows: List<FlowPlan>, ledger: LedgerSnapshot,
    cursor: (Script) -> VerifiedProgress?,
): QuickWork {
    val helpers = games.associateWith { runCatching { assist(it) }.getOrNull() }
    val incidents = scripts.mapNotNull { runCatching { Reports.latest(this,it) }.getOrNull() }
    val checkpoint = scripts.firstNotNullOfOrNull { script -> cursor(script)?.let { script to it } }
    return quickWork(games,scripts,flows,ledger,incidents,checkpoint,helpers::get)
}
