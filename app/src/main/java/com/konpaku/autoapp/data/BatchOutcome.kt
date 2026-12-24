package com.konpaku.autoapp.data

import kotlinx.serialization.Serializable

/** Extra evidence for reporting, never a replacement for the ledger's verified state. */
@Serializable
enum class TaskDetail { UNKNOWN, AUTOMATIC, ASSISTED, CONDITION, OPTIONAL, HOME_MISS }

internal fun TaskRecord.outcomeText(fallback: String): String = branchLabel() ?: when (state) {
    TaskState.VERIFIED -> when (detail) {
        TaskDetail.AUTOMATIC -> "自动完成"
        TaskDetail.ASSISTED -> "人工协助完成"
        TaskDetail.CONDITION -> "条件已满足"
        else -> fallback
    }
    TaskState.SKIPPED -> if (carried) "此前已完成" else if (detail == TaskDetail.OPTIONAL) "超时跳过" else fallback
    TaskState.FAILED -> if (detail == TaskDetail.HOME_MISS) "主页缺少入口" else fallback
    else -> fallback
}

internal fun List<TaskRecord>.completionSummary(): String {
    val verified = filter { !it.isLaunch && it.state == TaskState.VERIFIED }
    val automatic = verified.count { it.detail == TaskDetail.AUTOMATIC }
    val helped = verified.count { it.detail == TaskDetail.ASSISTED }
    val conditions = verified.count { it.detail == TaskDetail.CONDITION }
    return listOfNotNull(
        if (automatic > 0) "自动完成 $automatic" else null,
        if (helped > 0) "人工协助 $helped" else null,
        if (conditions > 0) "条件已满足 $conditions" else null,
        if (verified.size > automatic+helped+conditions) "已验证 ${verified.size-automatic-helped-conditions}" else null,
    ).joinToString(" · ")
}
