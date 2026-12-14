package com.konpaku.autoapp.data

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RunReportTest {
    @get:Rule val tmp = TemporaryFolder()
    private val script = Script(Game("test.a", "甲"), "日常", listOf(Step("打开菜单")))
    private val record = TaskRecord("first", "2026-12-13", script.game.pkg, script.game.name,
        "plan", "流程", "part", script.id, script.name, 1, TaskState.FAILED, 100, 450,
        step = 1, reason = "等待目标超时", failureImage = "failure-320.jpg")

    @Test fun durationIsWallClockSpanAndCountersKeepUncertainDistinct() {
        val items = listOf(record,
            record.copy(scriptId = "second", partId = "two", state = TaskState.REVIEW, startedAt = 451, updatedAt = 930),
            record.copy(pkg = "test.b", partId = "three", state = TaskState.SKIPPED),
            record.copy(scriptId = "fourth", partId = "four", state = TaskState.VERIFIED))
        val report = Reports.group(items, emptyList()).single()
        assertEquals(830L, report.duration)
        assertEquals(2, report.games)
        assertEquals(2, report.interrupted)
        assertEquals(1, report.breakdown[TaskState.VERIFIED])
        assertEquals(1, report.breakdown[TaskState.SKIPPED])
    }

    @Test fun sidecarCanDiagnoseStandaloneRunWithoutDuplicatingFlowHistory() {
        val store = Store(tmp.root)
        store.file(script, "failure-detail.txt").writeText("320\t1\tfailure-320.jpg\t等待目标超时")
        val incident = requireNotNull(Reports.latest(store, script))
        assertEquals(record.step, incident.step)
        assertEquals(record.reason, incident.reason)
        assertEquals(record.failureImage, incident.failureImage)
        assertEquals(record, Reports.group(listOf(record), listOf(incident)).single().items.single())
        assertNull(Reports.group(emptyList(), listOf(incident)).single().duration)
        val next = record.copy(runId = "other", startedAt = 4_000, updatedAt = 6_000, failureImage = "")
        assertEquals(listOf(next, incident), Reports.group(listOf(next), listOf(incident)).flatMap { it.items })
    }

    @Test fun noUnrelatedScreenshotOrOutsideFileCanBeUsed() {
        val store = Store(tmp.root)
        store.file(script, record.failureImage).writeText("sample")
        store.file(script, "failure.jpg").writeText("overwritten")
        store.file(script, "failure-1250.jpg").writeText("unrelated")
        assertEquals(record.failureImage, Reports.image(store, script, record))
        assertEquals("", Reports.image(store, script, record.copy(scriptId = "other")))
        assertEquals("", Reports.image(store, script, record.copy(failureImage = "../asset.jpg")))
        assertEquals("", Reports.image(store, script, record.copy(failureImage = "failure.jpg")))
        assertEquals("", Reports.image(store, script, record.copy(failureImage = "failure-1250.jpg")))
        store.file(script, "failure-detail.txt").writeText("bad\tline")
        assertNull(Reports.latest(store, script))
    }
}
