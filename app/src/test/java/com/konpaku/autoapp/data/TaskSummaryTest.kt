package com.konpaku.autoapp.data

import org.junit.Test
import org.junit.Assert.*

class TaskSummaryTest {
    private val item = TaskRecord("run","2026-12-13","pkg","示例","p","流程","id","s","任务",
        1,TaskState.VERIFIED,10,1010)
    @Test fun durationExcludesSkippedLaunchPendingAndUntimedChecks() {
        val report=RunReport(listOf(item,item.copy(state=TaskState.SKIPPED),item.copy(state=TaskState.PENDING),
            item.copy(partId="@launch"),item.copy(planId="",state=TaskState.FAILED),item.copy(state=TaskState.RUNNING)))
        val s=listOf(report).taskSummary()
        assertEquals(1,s.timed)
        assertEquals(1000L,s.totalMs)
        assertEquals(1,s.skipped)
        assertEquals(1,s.verified)
        assertEquals(1,s.failed)
        assertNull(emptyList<RunReport>().taskSummary().averageMs)
    }
    @Test fun groupsUseOnlyCategoryAndRetainPreviousReview() {
        val incidents=listOf(item.copy(state=TaskState.REVIEW,reason="账号名字 · 等待点击结果超时"),
            item.copy(state=TaskState.FAILED,reason="等待点击结果超时",updatedAt=3010),
            item.copy(state=TaskState.FAILED,reason="断开",updatedAt=9))
        val s=listOf(RunReport(incidents)).taskSummary()
        assertEquals(listOf("结果未验证" to 2, "设备或授权" to 1),s.causes)
        assertEquals(2000L,s.averageMs)
        assertEquals(1,s.review)
    }
}
