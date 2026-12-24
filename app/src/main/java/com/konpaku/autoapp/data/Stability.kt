package com.konpaku.autoapp.data

import java.security.MessageDigest
import com.konpaku.autoapp.engine.resultMarker
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal enum class AttemptResult { VERIFIED, TARGET_MISS, RESULT_MISS, OPTIONAL }

@Serializable
internal data class Observation(
    val result: AttemptResult, val lookup: Long = 0, val confirm: Long = 0, val version: Long = 0,
    val extraMs: Long = 0,
)

internal class Track(val samples: List<Observation>) {
    val passed = samples.count { it.result == AttemptResult.VERIFIED }
    val absent = samples.count { it.result == AttemptResult.OPTIONAL }
    val targets = samples.count { it.result == AttemptResult.TARGET_MISS }
    val results = samples.count { it.result == AttemptResult.RESULT_MISS }
    val tested get() = passed + targets + results
    val percent get() = if (tested == 0) null else 100 * passed / tested
    val unstable get() = (targets + results >= 2 && passed * 10 < tested * 9) ||
        samples.lastOrNull()?.result in setOf(AttemptResult.RESULT_MISS, AttemptResult.TARGET_MISS)
    fun outdated(version: Long) = version > 0 && samples.any { it.version > 0 && it.version != version } &&
        samples.none { it.version == version && it.result == AttemptResult.VERIFIED }
    // Require three recent, uninterrupted, verified observations of this exact version.
    fun typical(version: Long, result: Boolean): Long {
        if (unstable || version <= 0L) return 0
        val times = samples.asReversed().takeWhile { it.result == AttemptResult.VERIFIED && it.version == version }
            .take(7).map { if (result) it.confirm else it.lookup }.filter { it in 1..3_600_000L }.sorted()
        return if (times.size < 3) 0 else times[times.size / 2]
    }

    fun timing(version: Long): Timing {
        val added = samples.filter { version > 0 && it.version == version && it.extraMs in 1..20_000L }
        return Timing(typical(version,false), typical(version,true), added.size,
            added.count { it.result == AttemptResult.VERIFIED }, added.lastOrNull()?.extraMs ?: 0L)
    }
}

internal data class Timing(val lookup: Long, val confirm: Long, val added: Int, val passed: Int, val latest: Long) {
    val slowest get() = maxOf(lookup,confirm)
    val phase get() = if (confirm > lookup) "点击结果" else "查找目标"
}

/** Only aggregate bounded histories of the same rule. A rename does not change recognition. */
internal class Stability(private val store: Store, private val script: Script, val version: Long) {
    private val file = store.stabilityFile(script)
    private val json = Json { ignoreUnknownKeys = true }
    private val history = runCatching {
        check(file.length() in 1..2_000_000)
        json.decodeFromString<Map<String,List<Observation>>>(file.readText()).toMutableMap()
    }.getOrElse { linkedMapOf() }
    private val keys = java.util.IdentityHashMap<Step,String>()
    val addresses = buildList<StepAddress> {
        fun visit(steps: List<Step>, parent: StepAddress?, positive: Boolean) {
            steps.forEachIndexed { i, step ->
                if (!step.enabled) return@forEachIndexed
                val address = StepAddress(i,parent,positive)
                if (step.kind !in setOf(Kind.IF,Kind.LOOP,Kind.STOP)) add(address)
                if (step.yes.isNotEmpty()) visit(step.yes,address,true)
                if (step.no.isNotEmpty()) visit(step.no,address,false)
            }
        }
        visit(script.steps,null,true)
    }
    private val positions = java.util.IdentityHashMap<Step,StepAddress>().apply {
        addresses.forEach { put(it.step(script),it) }
    }
    private fun key(step: Step) = keys.getOrPut(step) {
        val address = positions[step] ?: if (script.steps.size == 1) StepAddress(0) else null
        val next = address?.block(script)?.steps?.getOrNull(address.index + 1)
        val rule = step.copy(name="", aiNote=null, reviewHint=null, delayMs=0, frames=emptyList(),
            outcome = step.resultMarker(next))
        val content = address.toString() + json.encodeToString(rule)
        MessageDigest.getInstance("SHA-256").digest(content.toByteArray())
            .take(16).joinToString("") { (it.toInt() and 255).toString(16).padStart(2,'0') }
    }
    fun track(step: Step) = Track(history[key(step)].orEmpty())
    internal fun ruleId(step: Step): String = key(step)
    internal fun previousVersion(): Long? = history.values.toList().asReversed().firstNotNullOfOrNull { samples ->
        samples.lastOrNull { it.version > 0 && it.version != version }?.version
    }
    fun record(step: Step, result: AttemptResult, lookup: Long, confirm: Long = 0, extraMs: Long = 0) {
        val key = key(step)
        val entry = Observation(result, lookup.coerceIn(0,3_600_000), confirm.coerceIn(0,3_600_000), version,
            extraMs.coerceIn(0L,20_000L))
        history[key] = (history.remove(key).orEmpty().takeLast(19) + entry)
        while (history.size > 512) history.remove(history.keys.first())
        store.saveStability(script,json.encodeToString(history).toByteArray())
    }
    fun clear() {
        check(!file.exists() || file.delete()) { "无法清除统计" }
        history.clear()
    }
}
