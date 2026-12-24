package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Test

class ClickPlanTest {
    @Test fun boundedByTimeCountAndPage() {
        val plan = ClickPlan(ClickMode.RETRY)
        assertFalse(plan.canRepeat(1,799,true,true))
        assertTrue(plan.canRepeat(2,800,true,true))
        assertFalse(plan.canRepeat(3,800,true,true))
        assertFalse(plan.canRepeat(1,900,false,true))
        assertTrue(plan.copy(mode=ClickMode.UNTIL).canRepeat(1,900,false,true))
        assertFalse(plan.canRepeat(1,900,true,false))
        assertFalse(ClickPlan().canRepeat(1,9999,true,true))
    }
    @Test fun requiresBoundedInput() {
        assertTrue(runCatching { ClickPlan(ClickMode.RETRY).checkInput(false) }.isFailure)
        assertTrue(runCatching { ClickPlan(ClickMode.COUNT,100).checkInput(false) }.isFailure)
        ClickPlan(ClickMode.COUNT,2).checkInput(false)
    }
}
