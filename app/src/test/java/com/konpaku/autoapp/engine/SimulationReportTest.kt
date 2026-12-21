package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SimulationReportTest {
    @get:Rule val temporary = TemporaryFolder()
    private val game = Game("example.simulation","Demo")
    private val button = Step("按钮",Kind.TAP_TEXT,x=82,y=60,text="Tasks",before="before-0.jpg")

    @Test fun enumeratesBothBranchesOnceAndRetainsEditableNestedAddresses() {
        val loop = Step("重复",Kind.LOOP,count=999,yes=listOf(button.copy(enabled=false),button))
        val branch = Step("选择",Kind.IF,text="Tasks",otherwiseText="Home",yes=listOf(loop),no=listOf(button))
        val script = Script(game,"Check",listOf(branch.copy(enabled=false),branch,Step("停止",Kind.STOP)))
        val positions = script.simulationPositions()
        assertEquals(5,positions.size)
        assertEquals(listOf(1,1,1,1,2),positions.map { it.root })
        assertTrue(positions[2].label(script).contains("循环"))
        assertFalse(positions[3].positive)
        val changed = positions[2].replace(script,button.copy(name="修正"))
        assertEquals("修正",positions[2].step(changed).name)
        assertEquals(button,positions[3].step(changed))
    }

    @Test fun ambiguousIncidentAndSourceOnlyChecksCannotInflateHistory() {
        val source = SimulationProbe(SimulationStatus.MATCH,"matched")
        val fail = SimulationProbe(SimulationStatus.FAILED,"missing")
        val row = SimulationRow(StepAddress(0),source,source,listOf(
            TestedFrame("异常",source,true),TestedFrame("同页",source),TestedFrame("旧版",fail),
            TestedFrame("加载",SimulationProbe(SimulationStatus.CHECK,"loading"))))
        assertEquals(1,row.passed)
        assertEquals(2,row.tested)
        assertEquals(1,row.incidents)
        assertEquals(SimulationStatus.CHECK,row.status)
        val report = SimulationReport(listOf(row,row.copy(witnesses=emptyList()),
            row.copy(source=fail,witnesses=emptyList())),emptyList())
        assertEquals(1,report.failures)
        assertEquals(1,report.matched)
        assertEquals(1,report.checks)
        assertEquals(2,report.tested)
    }

    @Test fun samePositionFromAnotherRecordingMustNotBorrowOldScreenshot() {
        assertTrue(button.sameRecording(button.copy(kind=Kind.TAP_IMAGE,text="",image="icon.png")))
        assertFalse(button.sameRecording(button.copy(before="before-1.jpg")))
        assertFalse(button.sameRecording(button.copy(x=125)))
        val store = Store(temporary.newFolder())
        val original = Script(game,"Demo",listOf(button))
        store.snapshot(original,button.before,byteArrayOf(3,4))
        store.save(original)
        val changed = original.copy(steps=listOf(button.copy(text="Inbox")))
        store.save(changed)
        store.snapshot(changed,button.before,byteArrayOf(1,2))
        val stored = SimulationHistory(changed,store,emptyList()).samples(StepAddress(0)).toList()
        assertTrue(stored.any { it.bytes()?.contentEquals(byteArrayOf(3,4)) == true })
        val moved = changed.copy(steps=listOf(button.copy(before="before-5.jpg")))
        assertTrue(SimulationHistory(moved,store,emptyList()).samples(StepAddress(0)).none())
        assertArrayEquals(byteArrayOf(1,2),store.file(changed,button.before).readBytes())
    }

    @Test fun optionalTargetsAreNotFailuresAndRetryCountsReflectRealAttempts() {
        val track = Track(listOf(Observation(AttemptResult.OPTIONAL),Observation(AttemptResult.RESULT_MISS),
            Observation(AttemptResult.VERIFIED)))
        val notes = button.copy(onTimeout=TimeoutAction.SKIP_STEP).simulationNotes(track)
        assertTrue(notes.any { "通过 1/2" in it && "结果未确认 1 次" in it })
        assertTrue(notes.any { "可选目标缺席 1 次" in it })
        assertTrue(notes.any { "跳过当前步骤" in it })
    }
}
