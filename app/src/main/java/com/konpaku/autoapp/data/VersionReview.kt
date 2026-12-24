package com.konpaku.autoapp.data

import com.konpaku.autoapp.engine.audit
import com.konpaku.autoapp.engine.simulationPositions
import kotlinx.serialization.Serializable

/** Local to this installation. Acknowledgement never writes to Stability. */
@Serializable
internal data class VersionMemory(
    val current: Long = 0,
    val previous: Long = 0,
    val seen: Set<String> = emptySet(),
    val known: Set<String> = emptySet(),
    val affected: Set<String> = emptySet(),
)

internal data class VersionConcern(val address: StepAddress?, val message: String, val token: String)
internal data class ScriptConcerns(val script: Script, val issues: List<VersionConcern>)
internal data class VersionReview(val game: Game, val memory: VersionMemory, val scripts: List<ScriptConcerns>) {
    fun acknowledged() = memory.copy(seen = memory.seen + scripts.flatMap { row -> row.issues.map { it.token } })
}

/** The same installed code can return after rollback. An intervening version invalidates older passes. */
private fun Track.versionIssue(current: Long): String? {
    val recent = samples.asReversed().takeWhile { it.version == current }
        .firstOrNull { it.result != AttemptResult.OPTIONAL }
    return when (recent?.result) {
        AttemptResult.VERIFIED -> null
        AttemptResult.RESULT_MISS -> "当前版本未确认操作结果"
        AttemptResult.TARGET_MISS -> "当前版本找不到目标"
        else -> when {
            samples.any { it.version > 0L && it.version != current } -> "有其他版本样本，当前版本尚未验证"
            samples.lastOrNull()?.result == AttemptResult.OPTIONAL -> "仅可选跳过，尚未验证"
            else -> "尚无当前版本实测"
        }
    }
}

/** Unknown package versions never replace a valid baseline. No game launch, OCR or input here. */
internal fun Store.reviewUpdate(
    scripts: List<Script>, current: Long, saved: VersionMemory, readable: (Script,String) -> Boolean,
): VersionReview {
    val game = scripts.first().game
    require(scripts.all { it.game.pkg == game.pkg })
    fun empty(memory: VersionMemory) = VersionReview(game,memory,emptyList())
    if (current <= 0L) return empty(saved)
    val books = scripts.map { Stability(this,it,current) }
    val previous = when {
        saved.current > 0L && saved.current != current -> saved.current
        saved.previous > 0L -> saved.previous
        else -> books.firstNotNullOfOrNull { it.previousVersion() } ?: 0L
    }
    val known = scripts.mapTo(mutableSetOf()) { it.id }
    val legacy = scripts.indices.filter { books[it].previousVersion() != null }.map { scripts[it].id }
    val memory = if (saved.current == current && saved.previous == previous)
        saved.copy(known=known,affected=saved.affected.intersect(known) + legacy)
    else VersionMemory(current,previous,known=known,
        affected=if (previous == 0L) emptySet() else saved.known.ifEmpty { known }.intersect(known) + legacy)
    if (previous == 0L) return empty(memory)
    val outstanding = mutableSetOf<String>()
    val rows = scripts.mapIndexedNotNull { index, script ->
        if (script.id !in memory.affected || script.steps.none { it.enabled }) return@mapIndexedNotNull null
        val book = books[index]
        val issues = mutableListOf<VersionConcern>()
        fun flag(address: StepAddress?, message: String) {
            val rule = address?.let { book.ruleId(it.step(script)) } ?: "structure"
            val token = "${script.id}/$address/$rule/$message"
            outstanding += token
            if (token !in memory.seen) issues += VersionConcern(address,message,token)
        }
        val cache = mutableMapOf<String,Boolean>()
        val report = script.audit { file -> cache.getOrPut(file) { readable(script,file) } }
        report.issues.filter { it.blocking }.forEach { flag(it.address,it.reason) }
        val observed = book.addresses.toSet()
        for (address in script.simulationPositions()) {
            val step = address.step(script)
            if (step.lostJump) flag(address,"原超时跳转已失效，请重新设置")
            if (address !in observed) continue
            val message = book.track(step).versionIssue(current) ?: continue
            flag(address,message)
        }
        if (issues.isEmpty()) null else ScriptConcerns(script,issues)
    }
    // If an issue was fixed, report a later recurrence even when the old one was dismissed.
    return VersionReview(game,memory.copy(seen = memory.seen.intersect(outstanding)),rows)
}
