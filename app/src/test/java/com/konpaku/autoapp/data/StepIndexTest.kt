package com.konpaku.autoapp.data

import org.junit.Assert.*
import org.junit.Test

class StepIndexTest {
    @Test fun nextMatchKeepsBranchOrderWhenTheEditedRowNoLongerMatches() {
        val tap=Step("按钮", Kind.TAP_TEXT,text="Open")
        val script=Script(Game("demo","示例"),"分支",listOf(tap,
            Step("入口", Kind.IF,yes=listOf(tap),no=listOf(tap)),tap))
        val rows=script.stepIndex()
        val first=StepAddress(0)
        val left=StepAddress(0,StepAddress(1))
        val right=StepAddress(0,StepAddress(1),false)
        val choices=setOf(first,left,right)
        assertEquals(first,rows.nextMatch(null,choices))
        assertEquals(right,rows.nextMatch(left,choices-left))
        assertEquals(first,rows.nextMatch(right,choices))
        assertNull(rows.nextMatch(left,setOf(left)))
        assertNull(rows.nextMatch(first,emptySet()))
        assertNull(emptyList<StepEntry>().nextMatch(null,choices))
    }

    @Test fun indexFindsNestedTextAndRespectsParentAvailability() {
        val tap=Step("图标",Kind.TAP_IMAGE,image="a.png",reviewHint=ReviewHint("手动标记"))
        val s=Script(Game("demo","示例"),"测试",listOf(
            Step("开关",Kind.IF,yes=listOf(tap),no=listOf(tap.copy(text="REWARD")),enabled=false),
            tap.copy(onTimeout=TimeoutAction.SKIP_STEP)))
        val list=s.stepIndex()
        assertEquals(3,list.count { it.matches("#1", StepFilter.DISABLED) })
        assertEquals(1,list.count { it.matches("手动",StepFilter.INCOMPLETE) })
        assertEquals("REWARD",list.single { it.matches("reward",StepFilter.ALL) }.at.step(s).text)
        assertEquals(1,list.count { it.matches("",StepFilter.OPTIONAL) })
    }
}
