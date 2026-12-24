package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import java.util.IdentityHashMap
import org.junit.Assert.*
import org.junit.Test

class PausedEditsTest {
    private val game = Game("sample.local","示例")
    private val click = Step("打开",Kind.TAP_TEXT,text = "邮件",outcome = Outcome("收件箱"))
    private val wait = Step("等待",Kind.WAIT_TEXT,text = "主页")
    private val jump = wait.copy(onTimeout = TimeoutAction.JUMP, jumpBy = 1)
    private val loop = Step("重复",Kind.LOOP,count = 3,yes = listOf(jump,click,wait))
    private val gate = Step("分支",Kind.IF,text = "有",otherwiseText = "无",yes = listOf(wait.copy()),no = listOf(loop))
    private val script = Script(game,"演示",listOf(gate))
    private val point = requireNotNull(InsertionPoint.child(script,click,0,1,false,byteArrayOf(1)))

    @Test fun clipIsInsertedOnlyInActiveLoopAndOldJumpStillTargetsSameStep() {
        val updated = point.mergeInserted(listOf(wait.copy(name = "新增")))
        val at = point.afterInsertion(updated)
        assertSame(click,at.step(updated))
        assertEquals(2,at.index)
        assertEquals(2,at.block(updated).steps.first().jumpBy)
        assertSame(gate.yes,updated.steps.first().yes)
        assertEquals(1,point.address.index)
        val owners = IdentityHashMap<Step,Step>()
        owners.bindRevision(script,updated,point.address,at)
        assertEquals(4,owners[loop]!!.yes.size)
        assertSame(updated.steps.first(),owners[gate])
        assertNull(owners[click])
        assertThrows(IllegalStateException::class.java) {
            point.afterInsertion(updated.copy(steps = listOf(updated.steps.first().copy(yes = emptyList()))))
        }
    }

    @Test fun receiptEditChangesOnlyCompletionAndSurvivesRoundTransition() {
        val result = Outcome("新页面")
        val pending = requireNotNull(ReceiptPoint.at(script,click,0,click.outcome!!))
        val edited = pending.withMarker(result)
        assertEquals(point.address,pending.address)
        assertEquals(click.copy(outcome = result,manual = true),pending.address.step(edited))
        assertEquals(Outcome("收件箱"),pending.address.step(script).outcome)
        val owners = IdentityHashMap<Step,Step>()
        owners.bindRevision(script,edited,pending.address)
        assertEquals(result,owners[click]?.outcome)
        assertEquals(result,owners[loop]!!.yes[1].outcome)
        assertThrows(IllegalArgumentException::class.java) { pending.withMarker(Outcome("")) }
    }

    @Test fun ambiguousAndGeneratedPathsAreNotRewritten() {
        val duplicate = gate.copy(yes = listOf(click))
        assertNull(ReceiptPoint.at(script.copy(steps = listOf(duplicate)),click,0,Outcome("结果")))
        val generated = loop.copy(demonstratedWidth = 1)
        assertNull(ReceiptPoint.at(script.copy(steps = listOf(generated)),click,0,Outcome("结果")))
        assertNull(ReceiptPoint.at(script,wait,0,Outcome("结果")))
        assertNull(ReceiptPoint.at(script,click,1,Outcome("结果")))
    }
}
