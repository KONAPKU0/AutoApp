package com.konpaku.autoapp.data

/** Some skips simply point to an earlier verified run. Do not count them as a new success or a miss. */
internal val TaskRecord.carried get() = state == TaskState.SKIPPED && reason == "本周期已验证"

internal fun List<TaskRecord>.batchCaption(): String {
    val rows=filterNot { it.isLaunch }
    val retained=rows.count { it.carried }
    val optional=rows.count { it.state==TaskState.SKIPPED && it.detail==TaskDetail.OPTIONAL && !it.carried }
    val waiting=rows.count { it.state==TaskState.SKIPPED && !it.carried && it.branchAction in
        setOf(BranchAction.DELAY,BranchAction.LATER) }
    val today=rows.count { it.state==TaskState.SKIPPED && !it.carried && it.branchAction==BranchAction.TODAY }
    val other=rows.count { it.state==TaskState.SKIPPED } - retained - optional - waiting - today
    return listOfNotNull(
        rows.completionSummary().takeIf { it.isNotEmpty() },
        if (retained>0) "此前已完成 $retained" else null,
        if (optional>0) "超时跳过 $optional" else null,
        if (waiting>0) "待重查 $waiting" else null,
        if (today>0) "今日跳过 $today" else null,
        if (other>0) "其他未执行 $other" else null,
    ).joinToString(" · ")
}

internal data class IncidentGroup(val latest:TaskRecord,val count:Int,val days:Int,val resolved:Boolean)
internal fun List<TaskRecord>.incidentGroups():List<IncidentGroup> {
    val latestSuccess=filter { it.state==TaskState.VERIFIED }.groupBy { listOf(it.pkg,it.scriptId,it.planId,it.partId) }
        .mapValues { entry -> entry.value.maxOf { it.updatedAt } }
    return filter { it.needsAttention }.groupBy { listOf(it.pkg,it.scriptId,it.planId,it.partId,it.step.toString()) }
        .map { (key, incidents) ->
            val last=incidents.maxBy { it.updatedAt }
            IncidentGroup(last,incidents.size,incidents.distinctBy { it.date }.size,
                (latestSuccess[key.dropLast(1)] ?: 0L)>last.updatedAt)
        }.sortedWith(compareBy<IncidentGroup>{it.resolved}.thenByDescending { it.days }
            .thenByDescending { it.count }.thenByDescending { it.latest.updatedAt })
}

internal data class SlowRule(val script:Script,val label:String,val ms:Long,val phase:String)
internal fun rankedWaits(scripts:List<Script>,store:Store,versions: Map<String,Long>):List<SlowRule> =
    scripts.flatMap { script ->
        val version=versions[script.game.pkg] ?: return@flatMap emptyList()
        val book=Stability(store,script,version)
        book.addresses.mapNotNull { address ->
            val step=address.step(script)
            val timing=book.track(step).timing(version)
            if (timing.slowest <= 0) null else SlowRule(script,address.label(script)+" · "+step.name,timing.slowest,timing.phase)
        }
    }.sortedByDescending { it.ms }.take(5)

/** A signal for inspection, never an instruction to move the target or change its threshold. */
internal fun Track.changedOnSameVersion(version: Long): Boolean {
    if (version <= 0) return false
    val latest=samples.takeLast(5)
    if (latest.size<4 || latest.any { it.version!=version }) return false
    return latest.takeLast(2).all { it.result==AttemptResult.TARGET_MISS } &&
        latest.dropLast(2).count { it.result==AttemptResult.VERIFIED }>=2
}
