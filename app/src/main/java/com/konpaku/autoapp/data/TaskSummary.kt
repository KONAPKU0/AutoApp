package com.konpaku.autoapp.data

internal data class TaskSummary(
    val verified:Int, val failed:Int, val review:Int, val skipped:Int,
    val timed:Int, val totalMs:Long, val causes:List<Pair<String,Int>>
) {
    val averageMs:Long? get()=if(timed==0) null else totalMs/timed
}

private fun TaskRecord.problemGroup():String {
    val message=reason.substringAfterLast(" · ")
    return when {
        "维护" in message -> "游戏维护"
        "登录" in message || "付费" in message || "手动验证" in message -> "登录或受限页面"
        "网络" in message || "重试" in message -> "网络与重试"
        "加载" in message || "更新" in message -> "加载或更新"
        "确认" in message || "弹窗" in message -> "弹窗待处理"
        "点击结果" in message || "标志" in message -> "结果未验证"
        "超时" in message || "时限" in message -> "等待超时"
        "Shizuku" in message || "虚拟屏" in message || "设备" in message || "断开" in message -> "设备或授权"
        "停止" in message || "中断" in message || "退出" in message -> "执行中断"
        else -> "其他待检查"
    }
}

internal fun List<RunReport>.taskSummary():TaskSummary {
    val rows=flatMap { it.items }.filterNot { it.isLaunch }
    fun count(state:TaskState)=rows.count { it.state==state }
    val observed=rows.filter { it.planId.isNotBlank() && it.updatedAt>it.startedAt &&
        (it.needsAttention || it.state==TaskState.VERIFIED) }
    val problems=rows.filter { it.needsAttention }.groupingBy { it.problemGroup() }.eachCount()
        .toList().sortedByDescending { it.second }
    return TaskSummary(count(TaskState.VERIFIED),count(TaskState.FAILED),count(TaskState.REVIEW),
        count(TaskState.SKIPPED),observed.size,observed.sumOf { it.updatedAt-it.startedAt },problems)
}
