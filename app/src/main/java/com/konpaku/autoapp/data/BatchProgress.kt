package com.konpaku.autoapp.data

/** Runs on the playback thread. Commit RUNNING before dispatch so a crash cannot replay a claim. */
internal class BatchProgress(val ledger: DailyLedger, val run: BatchRun, private val resumed: TaskRecord? = null) {
    var current = -1
        private set
    private var open = false
    var verified = 0
        private set
    var completedTasks = 0
        private set
    var review = 0
        private set
    var failed = 0
        private set
    var blocked = 0
        private set
    var skipped = 0
        private set
    private var exitSkips = 0
    private var launchSkipped = false
    var assisted = 0
        private set
    var satisfied = 0
        private set
    var deferred = false
        private set
    private val parts = run.plan.parts.associateBy { it.id }
    private val scheduled = run.items.mapNotNull { it.part?.id }.toSet()

    /** Check at execution time, after the preceding segment committed its final result.
     * When re-running all tasks a previous run's success cannot satisfy a newly skipped parent. */
    fun mayBegin(index: Int): Boolean {
        check(!open)
        if (launchSkipped) {
            ledger.mark(run,index,TaskState.SKIPPED,"启动脚本按条件跳过")
            blocked++
            return false
        }
        var required = run.items[index].part?.requiresId.orEmpty()
        if (required.isEmpty()) return true
        val state = ledger.snapshot.value
        val seen = mutableSetOf<String>()
        while (required.isNotEmpty()) {
            val part = parts[required]
            val record = part?.let { state.record(run.plan, run.date, it, run.sources[it.scriptId]) }
            if (part == null || !seen.add(required) || !part.eligible(run.date) ||
                record?.state != TaskState.VERIFIED || (required in scheduled && record.runId != run.runId)) {
                ledger.mark(run, index, TaskState.SKIPPED, "前置任务未验证，未执行此项")
                blocked++
                return false
            }
            required = part.requiresId
        }
        return true
    }
    val entries = mutableListOf<String>()
    fun begin(index: Int, script: Script, rounds: Int) {
        check(!open && run.items[index].script == script)
        ledger.mark(run,index,TaskState.RUNNING,resumed = resumed?.takeIf { index == 0 })
        current = index
        open = true
        entries.add("${System.currentTimeMillis()}\t${index+1}\t${script.id}\t$rounds\t${script.name}")
    }
    fun step(number: Int) {
        if (open) ledger.updateStep(run,current,number)
    }
    fun end(index: Int, confirmed: Boolean, failure: String, step: Int, image: String, acted: Boolean,
            skippedByRule: Boolean = false, helped: Boolean = false, satisfiedByCondition: Boolean = false,
            optionalSteps: Int = 0, branch: BranchReport? = null) {
        check(current == index && open)
        when {
            branch != null && branch.exit.action in setOf(BranchAction.TODAY,BranchAction.LATER,BranchAction.DELAY) -> {
                ledger.mark(run,index,TaskState.SKIPPED,branch.reason,step,lookupOnly=true,branch=branch)
                if (run.items[index].part == null) launchSkipped = true
                exitSkips++
                skipped++
            }
            confirmed && failure.isBlank() -> {
                val source = when {
                    helped -> TaskDetail.ASSISTED
                    branch != null || (satisfiedByCondition && !acted) -> TaskDetail.CONDITION
                    else -> TaskDetail.AUTOMATIC
                }
                ledger.mark(run,index,TaskState.VERIFIED,reason=branch?.reason.orEmpty(),step=step,
                    detail=source,optionalSteps=optionalSteps,branch=branch)
                if (run.items[index].part != null) {
                    completedTasks++
                    if (source == TaskDetail.ASSISTED) assisted++
                    if (source == TaskDetail.CONDITION) satisfied++
                }
                verified++
            }
            skippedByRule && !acted -> {
                ledger.mark(run,index,TaskState.SKIPPED,failure,step,image,lookupOnly=true,
                    detail=TaskDetail.OPTIONAL,optionalSteps=optionalSteps)
                skipped++
            }
            failure.isNotEmpty() && !acted -> {
                ledger.mark(run,index,TaskState.FAILED,failure,step,image)
                failed++
            }
            else -> {
                ledger.finish(run,index,false,failure.ifBlank { "缺少最终结果标志，请核实" },step,image)
                review++
            }
        }
        open = false
    }
    fun interrupted(reason: String, image: String, safeFailure: Boolean = false, homeMiss: Boolean = false) {
        if (!open) return
        if (homeMiss && safeFailure && run.deferFromHome) {
            ledger.mark(run,current,TaskState.FAILED,reason,failureImage=image,detail=TaskDetail.HOME_MISS)
            failed++
            deferred = true
            open = false
        } else end(current,false,reason,0,image,!safeFailure)
    }
    fun summary(): String = listOfNotNull("已验证 $completedTasks 项",
        if (assisted>0) "人工协助 $assisted 项" else null,
        if (satisfied>0) "条件已满足 $satisfied 项" else null,
        if (exitSkips>0) "按分支暂缓 $exitSkips 项" else null,
        if (skipped>exitSkips) "超时跳过 ${skipped-exitSkips} 项" else null,
        if (blocked>0) "前置未通过 $blocked 项" else null,
        if (failed>0) "失败 $failed 项" else null,
        if (review>0) "待核实 $review 项" else null).joinToString(" · ")
}
