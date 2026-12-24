package com.konpaku.autoapp.data

internal data class PathEntry(val time:Long,val round:Int,val step:Int,val type:String,val text:String) {
    val action get() = Kind.entries.firstOrNull { it.name==type }
    val route get() = action!=null || type in setOf("BRANCH","SKIP","POPUP","ITERATION","ROUTE","SHIFT")
    fun same(other:PathEntry) = round==other.round && step==other.step && type==other.type && text==other.text
}

internal fun readPath(lines:List<String>):List<PathEntry> = lines.takeLast(160).mapNotNull {
    val fields=it.split('\t',limit=5)
    if (fields.size!=5) return@mapNotNull null
    val time=fields[0].toLongOrNull()?.takeIf { it>0 } ?: return@mapNotNull null
    val round=fields[1].toIntOrNull()?.takeIf { it>0 } ?: return@mapNotNull null
    val step=fields[2].toIntOrNull()?.takeIf { it>=0 } ?: return@mapNotNull null
    PathEntry(time,round,step,fields[3],fields[4].take(160)).takeIf {
        it.route || it.type in setOf("RESULT","ISSUE","RESUME")
    }
}

internal data class RunPath(val entries:List<PathEntry>,val verified:List<PathEntry>) {
    val divergence:String? get() {
        val active=entries.filter { it.route }
        val prior=verified.filter { it.route }
        if (active.isEmpty() || prior.isEmpty() || entries.first().time<=verified.last().time) return null
        if (entries.any { it.type=="RESUME" }) return "本次从断点继续，没有比较完整路径。"
        if (entries.size>=160 || verified.size>=160) return "长流程仅保留最近 160 条记录，无法比较起点。"
        val i=(0 until minOf(active.size,prior.size)).firstOrNull { !active[it].same(prior[it]) }
        if (i!=null) return "首处路径差异 · 第 ${active[i].round} 轮第 ${active[i].step} 步\n上次核实「${prior[i].text}」\n本次「${active[i].text}」"
        if (active.size<prior.size) return "已记录的路径与上次核实的前段相同。上次下一项是「${prior[active.size].text}」。"
        if (active.size>prior.size) return "本次多出的第一项是「${active[prior.size].text}」。"
        return "步骤与分支顺序和上次核实一致。"
    }
    fun diagnosis(track:Track):String {
        val recent=track.samples.takeLast(10)
        val base="最近 ${recent.size} 次 · 核实 ${recent.count { it.result==AttemptResult.VERIFIED }} · 未定位 ${recent.count { it.result==AttemptResult.TARGET_MISS }} · 未确认 ${recent.count { it.result==AttemptResult.RESULT_MISS }}"
        if (recent.isEmpty()) return "这一步还没有同规则历史样本。"
        return base+"\n"+when (recent.last().result) {
            AttemptResult.RESULT_MISS -> "最近一次已发送动作。先核对操作后画面、加载时间和完成标志，避免重复点击。"
            AttemptResult.TARGET_MISS -> "最近一次未定位目标。先检查起始页面和遮挡，再用失败画面试识别。"
            AttemptResult.OPTIONAL -> "最近一次按可选规则跳过，请检查是否走到了预期分支。"
            AttemptResult.VERIFIED -> "最近一次已核实，请对照本次分支和中途弹窗。"
        }
    }
}

internal fun Store.runPath(script:Script,record:TaskRecord?=null):RunPath {
    fun load(fileName:String) = runCatching {
        val f=file(script,fileName)
        if (f.length() in 1..200_000L) readPath(f.readLines()) else emptyList()
    }.getOrDefault(emptyList())
    if (record!=null && record.scriptId==script.id && record.pkg==script.game.pkg &&
        record.runId=="detail-${script.id}-${record.updatedAt}") {
        val snapshot=runCatching {
            val f=file(script,"failure-path.tsv")
            val rows=if (f.length() in 1..200_000L) f.readLines() else emptyList()
            if (rows.firstOrNull()=="${record.updatedAt}\t${record.step}") readPath(rows.drop(1)) else emptyList()
        }.getOrDefault(emptyList())
        return RunPath(snapshot,load("verified-run.tsv"))
    }
    val last=load("last-run.tsv").takeIf { list -> record==null ||
        (script.id==record.scriptId && script.game.pkg==record.pkg &&
            list.all { it.time in record.startedAt..record.updatedAt }) }.orEmpty()
    return RunPath(last,load("verified-run.tsv"))
}
