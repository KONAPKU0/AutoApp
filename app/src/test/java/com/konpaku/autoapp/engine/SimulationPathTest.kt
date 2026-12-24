package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Test

class SimulationPathTest {
    private val tap = Step("按钮",Kind.TAP_TEXT,text="Tasks")
    private val report = SimulationReport(emptyList(),emptyList())
    private fun script(vararg steps: Step) = Script(Game("test.app","Demo"),"Test",steps.toList())

    @Test fun firstTimeoutJumpsInsideOnlyTheCurrentLoopRound() {
        val first = tap.copy(onTimeout=TimeoutAction.JUMP,jumpBy=2)
        val loop = Step("重复",Kind.LOOP,count=2,yes=listOf(first,tap,tap))
        val path = script(loop).simulatePath(report,PathScenario.ABSENT)
        assertEquals(listOf(0,2,0,1,2),path.events.drop(1).map { it.address.index })
        assertTrue(path.events.last().round.contains("2/2"))
        assertEquals(StepAddress(2,StepAddress(0)),path.events.last().address)
        assertTrue(path.summary.contains("跳过 2"))
    }

    @Test fun invalidJumpOrMissingEvidenceStopsBeforeAnotherAction() {
        val flow = script(tap.copy(onTimeout=TimeoutAction.JUMP,jumpBy=2),tap)
        assertTrue(flow.simulatePath(report,PathScenario.TIMEOUT).summary.contains("失效"))
        assertTrue(flow.simulatePath(report,PathScenario.RECORDED).summary.contains("证据不足"))
    }

    @Test fun skipNextCannotCrossTheCurrentBranch() {
        val optional = tap.copy(onTimeout=TimeoutAction.SKIP_NEXT,skipCount=5)
        val flow = script(Step("条件",Kind.IF,yes=listOf(optional,tap)),tap)
        val path = flow.simulatePath(report,PathScenario.ABSENT)
        assertEquals(StepAddress(1),path.events.last().address)
        assertTrue(path.summary.contains("跳过 2"))
    }

    @Test fun loadingAndAmbiguityCannotAuthorizeOptionalTimeoutSkip() {
        val flow = script(tap.copy(onTimeout=TimeoutAction.SKIP_SCRIPT),tap)
        for (scenario in listOf(PathScenario.LOADING,PathScenario.DUPLICATE,PathScenario.POPUP)) {
            val result = flow.simulatePath(report,scenario)
            assertEquals(1,result.events.size)
            assertTrue(result.summary.contains("跳过 0"))
        }
        assertTrue(flow.simulatePath(report,PathScenario.TIMEOUT).summary.contains("跳过当前脚本"))
        assertTrue(script(tap.copy(kind=Kind.WAIT_TEXT)).simulatePath(report,PathScenario.LOADING,5)
            .summary.contains("5000 ms"))
    }

    @Test fun alreadyRequiresExplicitAlternativeAndLargeLoopsAreBounded() {
        val flow = script(tap,tap.copy(otherwiseText="Done"))
        val path = flow.simulatePath(report,PathScenario.ALREADY)
        assertTrue(path.events.last().detail.contains("跳过"))
        assertTrue(script(tap).simulatePath(report,PathScenario.ALREADY).summary.contains("未遇适用"))
        val loop = Step("循环",Kind.LOOP,count=Int.MAX_VALUE,yes=listOf(tap))
        assertTrue(script(loop).simulatePath(report,PathScenario.YES).summary.contains("截断"))
    }

    @Test fun homeAndPendingResultsCannotBeAssumed() {
        val pending = tap.copy(onTimeout=TimeoutAction.HOME_SKIP,outcome=Outcome(text="Done"))
        val flow = script(pending,tap)
        assertTrue(flow.simulatePath(report,PathScenario.TIMEOUT).summary.contains("主页未配置"))
        assertTrue(flow.simulatePath(report.copy(homeReady=true),PathScenario.TIMEOUT).summary.contains("确认回到主页"))
        val result = flow.simulatePath(report,PathScenario.RESULT_TIMEOUT)
        assertTrue(result.summary.contains("完成条件超时"))
        assertTrue(result.summary.contains("跳过 0"))
        for (mode in FailureMode.entries) {
            val inherited = script(tap).copy(recovery=Recovery(mode))
            assertEquals(1,inherited.simulatePath(report,PathScenario.TIMEOUT).events.size)
        }
    }

    @Test fun pageRulesRequireOnlyTheExpectedMatchAndCanExplicitlySkip() {
        val branch = Step("分流",Kind.IF,yes=listOf(tap,tap.copy(name="结束页")),no=listOf(tap),pageRoutes=listOf(0,-1))
        assertEquals(SimulationStatus.FAILED,branch.classifyPageSample(0) { false }.status)
        assertTrue(branch.classifyPageSample(0) { true }.detail.contains("同时"))
        assertTrue(branch.classifyPageSample(0) { it!=tap }.detail.contains("误入"))
        assertTrue(branch.classifyPageSample(1) { it!=tap }.detail.contains("跳过"))
        val flow = script(branch)
        assertEquals(StepAddress(0,StepAddress(0),false),flow.simulatePath(report,PathScenario.YES).events.last().address)
        assertTrue(flow.simulatePath(report,PathScenario.NO).summary.contains("跳过 1"))
    }
}
