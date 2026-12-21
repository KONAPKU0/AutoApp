package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.recorder.OutcomeExtractor
import com.konpaku.autoapp.recorder.resultFrames
import java.io.File

internal enum class SampleKind { TARGET, RESULT, INCIDENT }

internal data class SimulationSample(
    val source: String,
    val kind: SampleKind,
    val file: File? = null,
    val memory: ByteArray? = null,
) {
    fun bytes(): ByteArray? {
        if (memory != null) return memory.takeIf { it.size in 1..LIMIT }
        if (file == null || !file.isFile || file.length() !in 1L..LIMIT.toLong()) return null
        return file.readBytes().takeIf { it.size in 1..LIMIT }
    }
    companion object { private const val LIMIT = 12 * 1024 * 1024 }
}

/** Only app-owned witnesses. No recursive directory walks or user-selected arbitrary paths. */
internal class SimulationHistory(
    private val script: Script, private val store: Store, records: List<TaskRecord>,
) {
    private val saved = store.file(script,"script.json").lastModified()
    private val incidents = (records + listOfNotNull(runCatching { Reports.latest(store,script) }.getOrNull()))
        .filter { it.needsAttention && it.step > 0 && it.scriptId == script.id && it.pkg == script.game.pkg }
        .sortedByDescending { it.updatedAt }.groupBy { it.step-1 }
    private val versions = store.revisions(script).take(3).mapNotNull { revision ->
        runCatching { revision.time to store.revisionScript(script,revision) }.getOrNull()
    }

    fun samples(address: StepAddress): Sequence<SimulationSample> = sequence {
        val group = address.block(script)
        val index = address.index
        val step = group.steps[index]
        val previous = group.steps.getOrNull(index-1).takeUnless { address.parent?.step(script)?.pageRoutes?.isNotEmpty() == true }
        // Playback logs only identify a top-level index. Never assign an outer failure to its children.
        if (address.parent == null) {
            val names = mutableSetOf<String>()
            for (incident in incidents[index].orEmpty()) {
                val path = Reports.image(store,script,incident)
                if (path.isBlank() || saved == 0L || incident.startedAt <= 0) continue
                if (saved > incident.startedAt) {
                    val revision = versions.lastOrNull { it.first >= incident.startedAt }?.second ?: continue
                    val old = revision.steps.getOrNull(index) ?: continue
                    if (!step.sameRecording(old)) continue
                }
                if (!names.add(path)) continue
                yield(SimulationSample("异常现场 ${names.size}",SampleKind.INCIDENT,store.file(script,path)))
                if (names.size == 2) break
            }
        }
        for (file in store.iconSamples(script,step))
            yield(SimulationSample("回放留样",SampleKind.TARGET,file))
        for (bytes in store.reviewSamples.forStep(script,step))
            yield(SimulationSample("操作前留样",SampleKind.TARGET,memory=bytes))
        if (previous != null && previous.enabled && previous.kind.isTap() &&
            OutcomeExtractor.follows(previous,step)) {
            for ((name,_) in resultFrames(group,index-1).filter { it.first != step.before }.take(2))
                yield(SimulationSample("上步关键帧",SampleKind.TARGET,store.file(script,name)))
        }
        for ((time,version) in versions) {
            val old = runCatching { address.step(version) }.getOrNull() ?: continue
            if (!old.enabled || !step.sameRecording(old)) continue
            fun historical(name: String): File {
                val base = store.file(script,name) // validate as a single asset name
                return File(store.file(script,"versions"),"$time/${base.name}")
            }
            yield(SimulationSample("旧版操作前",SampleKind.TARGET,historical(old.before)))
            if (old.after.isNotBlank() && step.kind.isTap())
                yield(SimulationSample("旧版操作后",SampleKind.RESULT,historical(old.after)))
        }
    }
}
