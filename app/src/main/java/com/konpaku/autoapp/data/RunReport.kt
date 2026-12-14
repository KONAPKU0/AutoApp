package com.konpaku.autoapp.data

import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs

internal val TaskRecord.needsAttention: Boolean
    get() = state == TaskState.FAILED || state == TaskState.REVIEW

internal data class RunReport(val items: List<TaskRecord>) {
    val start = items.minOf { it.startedAt }
    val end = items.maxOf { it.updatedAt }.coerceAtLeast(start)
    val games = items.distinctBy { it.pkg }.size
    val active = items.any { it.state == TaskState.RUNNING }
    val interrupted = items.count { it.needsAttention }
    val duration: Long? = if (items.all { it.planId.isEmpty() }) null else end - start
    val breakdown: Map<TaskState, Int> = items.groupingBy { it.state }.eachCount()
}

internal object Reports {
    /** The latest single-script failure is separate from the ledger. Never synthesize success
     * from a missing screenshot or promote an old pause into today's unfinished work. */
    fun latest(store: Store, script: Script): TaskRecord? {
        val file = store.file(script, "failure-detail.txt")
        if (!file.isFile) return null
        val fields = file.bufferedReader().use { it.readLine() }?.split('\t', limit = 4) ?: return null
        if (fields.size != 4) return null
        val stamp = fields[0].toLongOrNull()?.takeIf { it > 0 } ?: return null
        val step = fields[1].toIntOrNull()?.coerceAtLeast(0) ?: return null
        val day = Instant.ofEpochMilli(stamp).atZone(ZoneId.systemDefault()).toLocalDate()
        return TaskRecord(
            runId = "detail-${script.id}-$stamp", date = day.toString(),
            pkg = script.game.pkg, gameName = script.game.name, planId = "", planName = "最近一次异常",
            partId = "", scriptId = script.id, scriptName = script.name, rounds = 1,
            state = TaskState.FAILED, startedAt = stamp, updatedAt = stamp, step = step,
            reason = fields[3].take(240), failureImage = fields[2],
        )
    }

    /** Do not pair an overwritten failure.jpg with a past incident. */
    fun image(store: Store, script: Script, record: TaskRecord): String {
        if (script.id != record.scriptId || script.game.pkg != record.pkg) return ""
        val name = record.failureImage
        if (!name.matches(Regex("failure(-[0-9]+)?[.]jpg"))) return ""
        if (name != "failure.jpg") {
            val captured = name.substringAfter('-').substringBefore('.').toLongOrNull() ?: return ""
            if (captured !in record.startedAt..record.updatedAt) return ""
        }
        val file = store.file(script, name)
        if (!file.isFile || (name == "failure.jpg" && abs(file.lastModified() - record.updatedAt) > 3_000)) return ""
        return name
    }

    fun group(history: List<TaskRecord>, incidents: List<TaskRecord>): List<RunReport> {
        val extra = incidents.filter { incident ->
            history.none { item ->
                item.scriptId == incident.scriptId && item.pkg == incident.pkg &&
                    (incident.startedAt in item.startedAt..item.updatedAt ||
                        (incident.failureImage.isNotBlank() && incident.failureImage != "failure.jpg" &&
                            incident.failureImage == item.failureImage))
            }
        }
        return (history + extra).groupBy { it.runId }.values.map { rows ->
            RunReport(rows.sortedBy { it.startedAt })
        }.sortedByDescending { it.end }
    }
}
