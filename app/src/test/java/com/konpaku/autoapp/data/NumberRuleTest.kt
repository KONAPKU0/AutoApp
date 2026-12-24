package com.konpaku.autoapp.data

import com.konpaku.autoapp.engine.StableObservation
import com.konpaku.autoapp.engine.checkScript
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class NumberRuleTest {
    private val box = Region(100, 60, 210, 94)
    private val steps = listOf(Step("入口",Kind.TAP), Step("任务", Kind.TAP), Step("返回", Kind.TAP))
    private val script = Script(Game("test.local","示例"),"测试",steps)

    @Test fun fractionsAndFullWidthNumbersHaveSeparateParts() {
        assertEquals(187, NumberPart.CURRENT.parseQuantity(" １８７ ／ ２４０ "))
        assertEquals(240, NumberPart.MAXIMUM.parseQuantity("187 / 240"))
        assertEquals(0, NumberPart.CURRENT.parseQuantity("0/240"))
        assertEquals(12900, NumberPart.CURRENT.parseQuantity("12,900"))
        assertNull(NumberPart.MAXIMUM.parseQuantity("42"))
        for (bad in listOf("1/","3.5","20 30","12,34","1/2/3","999999999999","a5","")) {
            assertNull(NumberPart.CURRENT.parseQuantity(bad))
        }
    }

    @Test fun arithmeticLoopsHaveAnExplicitLimitAndZeroUsesTheOtherBranch() {
        val rule = NumberRule("次数",source="当前",op=NumberMath.DIVIDE,operand=10,use=NumberUse.REPEAT,limit=19)
        assertEquals(18,rule.evaluate(187)?.rounds)
        assertEquals(19,rule.evaluate(999)?.rounds)
        assertFalse(requireNotNull(rule.evaluate(9)).yes)
        assertEquals(1,rule.evaluate(0)?.rounds)
        assertFalse(requireNotNull(rule.copy(op=NumberMath.MINUS).evaluate(9)).yes)
        assertNull(rule.copy(op=NumberMath.TIMES).evaluate(Int.MAX_VALUE))
        assertEquals(197,rule.copy(op=NumberMath.PLUS).evaluate(187)?.value)
        assertNull(rule.copy(operand=0).evaluate(10))
        assertThrows(IllegalArgumentException::class.java) { rule.copy(limit=100).validate() }
        assertThrows(IllegalArgumentException::class.java) { rule.copy(name="当前").validate() }
    }

    @Test fun scopeStoresBeforeCurrentStepAndBothBranchesSurviveRoundTrip() {
        val saved = script.addNumberRule(0,0,0, NumberRule("当前", use=NumberUse.SAVE),box)
        val test = NumberRule("计算结果",source="当前",threshold=100)
        val changed = saved.addNumberRule(1,1,1,test,null)
        checkScript(changed,1,null)
        assertEquals(steps.take(1),changed.steps[1].yes)
        assertEquals(listOf(steps[1]),changed.steps[1].no)
        assertEquals(steps.last(),changed.steps.last())
        assertEquals(changed,Json.decodeFromString<Script>(Json.encodeToString(Script.serializer(),changed)))
        assertTrue(requireNotNull(test.evaluate(100)).yes)
        assertFalse(requireNotNull(test.evaluate(99)).yes)
        assertThrows(IllegalArgumentException::class.java) { script.addNumberRule(0,1,0,test,box) }
        assertThrows(IllegalArgumentException::class.java) { script.addNumberRule(0,1,0,NumberRule("数值"),null) }
        assertThrows(IllegalArgumentException::class.java) {
            checkScript(script.addNumberRule(0,1,0,NumberRule("数量"),Region(-1,0,20,21)),1,null)
        }
    }

    @Test fun comparisonAloneCannotMakeTwoDifferentReadingsStable() {
        val stability=StableObservation()
        assertFalse(stability.observe(true,187))
        assertFalse(stability.observe(true,189))
        assertTrue(stability.observe(true,189))
        assertFalse(stability.observe(null))
        assertFalse(stability.observe(false,0))
        assertTrue(stability.observe(false,0))
    }
}
