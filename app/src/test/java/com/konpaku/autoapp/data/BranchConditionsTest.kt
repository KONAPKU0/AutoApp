package com.konpaku.autoapp.data

import com.konpaku.autoapp.engine.checkScript
import com.konpaku.autoapp.ui.RecognitionRule
import com.konpaku.autoapp.ui.branchProblem
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class BranchConditionsTest {
    private val area = Region(20, 20, 90, 90)
    private val other = Region(100, 20, 200, 140)
    private val gate = Step("判断", Kind.IF, image = "a.png", otherwiseImage = "b.png",
        threshold = .92f, region = area, enhance = Enhancement(gray = true))
    private val script = Script(Game("test.local", "示例"), "测试", listOf(
        Step("操作一", Kind.TAP), Step("操作二", Kind.TAP), Step("返回", Kind.TAP)))

    @Test fun independentPicturesSurviveSaveAndCopy() {
        val second = gate.branchSide(true).copy(region = other, threshold = .81f,
            enhance = Enhancement(color = 0x123456, tolerance = 32, invert = true))
        val updated = gate.withConditions(gate.branchSide(false), second)
        val saved = script.guardRange(0,1,updated,1)
        checkScript(saved,1,null)
        val first = Json.decodeFromString<Script>(Json.encodeToString(saved)).steps.first()
        assertEquals(listOf(script.steps[0]), first.yes)
        assertEquals(listOf(script.steps[1]), first.no)
        assertEquals(gate.branchSide(false), first.branchSide(false))
        assertEquals(second, first.branchSide(true))
        val pasted = first.mapAssets { "copy-$it" }
        assertEquals("copy-a.png", pasted.image)
        assertEquals("copy-b.png", pasted.otherwiseImage)
        assertEquals(first.secondCondition, pasted.secondCondition)
    }

    @Test fun editingFirstSideKeepsLegacySecondaryAreaAndVariants() {
        val old = gate.copy(alternate = ImageMarker("c.png", other))
        val changed = old.withConditions(old.branchSide(false).copy(text = "任务", image = "", region = null),
            old.branchSide(true))
        assertEquals(old.branchSide(true),changed.branchSide(true))
        assertEquals(Enhancement(),changed.secondCondition?.enhance)
        assertEquals(old.alternate,changed.alternate)
        assertEquals(Enhancement(gray = true),changed.enhance)
        assertNull(changed.withConditions(changed.branchSide(false),
            changed.branchSide(true).copy(image = "d.png")).alternate)
    }

    @Test fun invalidSecondConditionIsRejectedBeforePlayback() {
        val styled = gate.withConditions(gate.branchSide(false),gate.branchSide(true))
        for (bad in listOf(ConditionStyle(other, .2f), ConditionStyle(other.copy(right=1500), .8f),
            ConditionStyle(area, .9f, templateBox = other))) {
            assertThrows(IllegalArgumentException::class.java) {
                checkScript(script.copy(steps = listOf(styled.copy(secondCondition = bad))),1,null)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            checkScript(script.copy(steps = listOf(styled.copy(otherwiseImage = "../b.png"))),1,null)
        }
    }

    @Test fun branchTimeoutCanJumpOutsideTheWrappedSteps() {
        val updated = script.guardRange(0,1,gate.copy(onTimeout = TimeoutAction.JUMP, jumpBy = 1),1)
        checkScript(updated,1,null)
        assertEquals(TimeoutAction.JUMP,updated.steps.first().onTimeout)
        assertEquals(script.steps.last(),updated.steps[updated.steps.first().jumpBy])
    }

    @Test fun identicalTextInDifferentRegionsIsSelectable() {
        val a = RecognitionRule.target(Step("条件",Kind.WAIT_TEXT,text="受取",region=area))
        assertNotNull(branchProblem(a,a.copy(text = "受取|领取")))
        assertNull(branchProblem(a, a.copy(region=other)))
        assertNull(branchProblem(a, RecognitionRule.target(gate.branchSide(true))))
    }
}
