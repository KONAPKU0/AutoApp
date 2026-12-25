package com.konpaku.autoapp.data

import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FlowTrialTest {
    @get:Rule val files = TemporaryFolder()
    private val game = Game("test.flow","示例")
    private val setup = Script(game,"打开",listOf(Step("入口")))
    private val tap = Step("选择",Kind.TAP_TEXT,text="甲",parameter="目标",image="old.jpg")
    private val loop = Step("重复",Kind.LOOP,parameter="次数",yes=listOf(tap))
    private val source = Script(game,"任务",listOf(Step("条件",Kind.IF,text="X",otherwiseText="Y",
        yes=listOf(loop),no=listOf(tap))))
    private val a = FlowPart(source.id)
    private val b = FlowPart(source.id,repeatCount=3,arguments=mapOf("目标" to "乙","次数" to "2"))
    private val hidden = FlowPart(source.id,days=setOf(7))
    private val flow = FlowPlan(game,"组合",parts=listOf(a,hidden,b))
    private val day = LocalDate.parse("2026-05-04")
    private val scripts = listOf(source,setup)

    @Test fun trialAndManagedBindTheSameBranchesWithoutRecordingProgress() {
        val db = DailyLedger(files.root){ Instant.parse("2026-05-04T12:00:00Z") }
        db.setDay(game,GameDay("UTC",4))
        db.configure(listOf(flow.id),setOf(flow.id))
        val before = db.snapshot.value
        val slots = source.trialPositions(listOf(flow))
        assertEquals(3,slots.size)
        val bound = slots.last().bind(source)
        slots.last().checkCurrent(bound,listOf(flow),scripts)
        assertEquals(source,slots.first().bind(source))
        assertEquals(listOf(source to 1,bound to 3),db.scheduledQueue(listOf(flow),scripts).single().queue)
        val condition = bound.steps.single()
        assertEquals(2,condition.yes.single().count)
        assertEquals("乙",condition.yes.single().yes.single().text)
        assertEquals("乙",condition.no.single().text)
        assertEquals("",condition.no.single().image)
        assertEquals("甲",source.steps.single().no.single().text)
        assertEquals(before,db.snapshot.value)
    }

    @Test fun editsInvalidatingASelectedTargetRequireReopeningIt() {
        val slot = source.trialPositions(listOf(flow)).last()
        val bound = slot.bind(source)
        assertThrows(IllegalStateException::class.java) {
            slot.checkCurrent(bound,listOf(flow.copy(parts=listOf(b,a))),scripts)
        }
        assertThrows(IllegalStateException::class.java) {
            slot.checkCurrent(bound,listOf(flow),listOf(source.copy(steps=listOf(tap))))
        }
        val required = source.copy(steps=listOf(tap.copy(parameterRequired=true)))
        assertThrows(IllegalArgumentException::class.java) { FlowTrial(flow,0).bind(required) }
        val valid = flow.copy(parts=listOf(b.copy(arguments=mapOf("目标" to "丙"))))
        assertEquals("丙",FlowTrial(valid,0).bind(required).steps.single().text)
    }

    @Test fun connectionTargetsFollowEligibleOrderAndRealParametersIncludingLaunch() {
        val entry = flow.copy(launchId=setup.id)
        assertEquals(listOf(FlowConnection(a.id,setup,source),FlowConnection(b.id,source,b.bind(source))),
            entry.connections(scripts,day))
        assertEquals(listOf(FlowConnection(a.id,b.bind(source),source)),
            flow.copy(parts=listOf(b,hidden,a)).connections(scripts,day))
        assertTrue(entry.copy(parts=listOf(hidden)).connections(scripts,day).isEmpty())
        assertEquals(listOf(hidden.id,b.id),flow.connections(scripts,day.plusDays(6)).map { it.toPartId })
    }
}
