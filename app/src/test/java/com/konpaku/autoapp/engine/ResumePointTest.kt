package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.nio.file.Files

class ResumePointTest {
    private val game=Game("sample.app","示例")
    private val tap=Step("打开",Kind.TAP_TEXT,text="任务")
    private val wait=Step("等待页面",Kind.WAIT_TEXT,text="活动记录")
    private val script=Script(game,"测试",listOf(tap,wait,wait.copy(text="明细")))
    private val part=FlowPart(script.id)
    private val plan=FlowPlan(game,"测试",parts=listOf(part))
    private val date=LocalDate.of(2026,12,13)
    private val rec=TaskRecord("run",date.toString(),game.pkg,game.name,plan.id,plan.name,
        part.id,script.id,script.name,1,TaskState.REVIEW,1000L,2000L,3)
    private fun points(r:TaskRecord=rec,s:Script=script,day:LocalDate=date) =
        s.restartPoints(r,LedgerSnapshot(records=listOf(r)),plan,day).map { it.index }

    @Test fun liveChoicePreservesPendingActionAndOnlySkipsNavigation() {
        assertEquals(ResumePoint.Mode.ARRIVED,script.livePoint(0,tap,false)?.mode)
        assertEquals(ResumePoint.Mode.RESULT,script.livePoint(0,tap,true)?.mode)
        assertEquals(ResumePoint.Mode.WAIT,script.livePoint(1,wait,false)?.mode)
        val claim=tap.copy(text="领取")
        val changed=script.copy(steps=listOf(claim,wait))
        assertNull(changed.livePoint(0,claim,false))
        assertEquals(ResumePoint.Mode.RESULT,changed.livePoint(0,claim,true)?.mode)
    }

    @Test fun excludesApprovalSensitiveLoadingAndNestedOrDisabledObservations() {
        for (label in listOf("OK","購入","Loading","确认|领取","密码")) {
            val unsafe=wait.copy(text=label)
            val model=script.copy(steps=listOf(tap,unsafe))
            assertNull(model.livePoint(1,unsafe,false))
            assertNull(model.livePoint(0,tap,true))
        }
        assertNull(script.livePoint(1,wait.copy(),false))
        val disabled=wait.copy(enabled=false)
        assertNull(script.copy(steps=listOf(disabled)).livePoint(0,disabled,false))
    }

    @Test fun restartNeverRewindsAcrossTouches() {
        assertEquals(listOf(2,1),points())
        assertEquals(listOf(1),points(rec.copy(step=1)))
        val action=tap.copy(outcome=Outcome(text="已完成"))
        assertTrue(points(rec.copy(step=1),script.copy(steps=listOf(action,wait))).isEmpty())
        assertTrue(points(rec.copy(step=1),script.copy(steps=listOf(tap.copy(kind=Kind.IF),wait))).isEmpty())
    }

    @Test fun oldFinishedAndRepeatedTasksCannotRestart() {
        assertTrue(points(day=date.plusDays(1)).isEmpty())
        assertTrue(points(rec.copy(rounds=2)).isEmpty())
        assertTrue(points(rec.copy(state=TaskState.VERIFIED)).isEmpty())
        assertTrue(points(rec.copy(partId="removed")).isEmpty())
        assertTrue(script.restartPoints(rec,LedgerSnapshot(),plan,date).isEmpty())
        assertTrue(script.restartPoints(rec,LedgerSnapshot(records=listOf(rec),history=listOf(
            rec.copy(runId="new",startedAt=3000))),plan,date).isEmpty())
    }

    @Test fun oneShotResumeSurvivesProcessRestartAndRejectsNewerProgress() {
        val dir=Files.createTempDirectory("checks").toFile()
        try {
            Store(dir).claimResume(script,rec)
            assertThrows(IllegalStateException::class.java) { Store(dir).claimResume(script,rec) }
            Store(dir).recordResult(script,"已完成")
            assertThrows(IllegalStateException::class.java) {
                Store(dir).claimResume(script,rec.copy(startedAt=3000L,updatedAt=4000L))
            }
        } finally { dir.deleteRecursively() }
    }
}
