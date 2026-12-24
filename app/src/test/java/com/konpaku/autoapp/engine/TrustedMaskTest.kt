package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Test

class TrustedMaskTest {
    private val step = Step("图标",Kind.TAP_IMAGE,60,60,image="i.png",before="b.jpg",
        templateBox=Region(32,32,88,88),region=Region(24,24,96,96),outcome=Outcome("目标页"))
    @Test fun onlyScopedSinglePurposeIconsCanParticipate() {
        assertTrue(step.mayRepairOnce())
        assertFalse(step.copy(name="领取消耗").mayRepairOnce())
        assertFalse(step.copy(name="確認").mayRepairOnce())
        assertFalse(step.copy(region=Region(0,0,1280,720)).mayRepairOnce())
        assertFalse(step.copy(outcome=null).mayRepairOnce())
    }
    @Test fun explicitTimeoutActionsAndBreakpointsWin() {
        TimeoutAction.entries.filter { it != TimeoutAction.INHERIT }.forEach {
            assertFalse(step.copy(onTimeout=it).mayRepairOnce())
        }
        assertFalse(step.copy(breakAfter=true).mayRepairOnce())
    }
}
