package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Test

class ScriptHealthTest {
    private val game=Game("test","测试")
    private val mark=ImageMarker("full.png",Region(1,2,100,110))
    private val wait=Step("完成",Kind.WAIT_IMAGE,image="done.png")
    private val click=Step("领取",Kind.TAP_IMAGE,image="ready.png")
    private val branch=Step("奖励",Kind.IF,image="ready.png",otherwiseImage="done.png",yes=listOf(click,wait),no=listOf(wait))
    private fun recipe(vararg s:Step)=Script(game,"领取",s.toList())
    @Test fun knownStatesSurviveLearningAndUndo() {
        val script=recipe(branch,wait)
        val revised=script.learnState(0,mark)
        assertEquals(mark,revised.steps[0].no.single().variants.single())
        assertEquals(mark,revised.steps[0].yes.last().variants.single())
        assertEquals(click,revised.steps[0].yes.first())
        assertEquals(mark,revised.steps[1].variants.single())
        assertEquals(script,revised.withoutState(mark.image))
    }
    @Test fun inferredWaitMatchesClickResult() {
        val s=recipe(click,wait).learnState(0,mark)
        assertEquals(mark,click.resultMarker(s.steps[1])?.variants?.single())
    }
    @Test fun noLearnedClicksOrActionBranches() {
        listOf(click,branch.copy(no=listOf(click)),Step("滑动",Kind.SWIPE)).forEach {
            assertThrows(IllegalArgumentException::class.java){checkScript(recipe(it.copy(variants=listOf(mark))),1,null)}
        }
    }
    @Test fun checksLimitsAndRegion() {
        for (bad in listOf(mark.copy(threshold=.7f),mark.copy(image="../bad.png"),mark.copy(region=Region(-1,0,1,2))))
            assertThrows(IllegalArgumentException::class.java){recipe(wait).learnState(0,bad)}
        assertThrows(IllegalArgumentException::class.java){checkScript(recipe(wait.copy(variants=List(9){mark})),1,null)}
    }
    @Test fun reviewNestedAssetsAndUnverifiedClaim() {
        val a=recipe(branch,click).audit { it!="done.png" }
        assertEquals(2,a.taps)
        assertEquals(1,a.checked)
        assertTrue(a.issues.any{it.blocking && it.index==0})
        assertTrue(a.issues.any{it.reason.contains("领取") && it.index==1})
        assertTrue(a.score<100)
    }
    @Test fun disabledStepDoesNotInflateWarnings() {
        assertEquals(100,recipe(click.copy(enabled=false),wait).audit {true}.score)
    }
}
