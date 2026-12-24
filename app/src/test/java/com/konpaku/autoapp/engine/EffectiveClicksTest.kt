package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Test

class EffectiveClicksTest {
    private val nav=Step("入口", Kind.TAP_TEXT,text="任务",outcome=Outcome(text="详情"))
    @Test fun defaultNavigationHasOneVisibleLimit(){
        assertTrue(nav.navigationRetryEnabled())
        assertTrue(nav.clickSummary(true).contains("最多点 3 次"))
        assertEquals("只点一次",nav.clickSummary(false))
        assertEquals("只点一次",nav.copy(allowRetry=false).clickSummary(true))
    }
    @Test fun explicitPlanOverridesAutomaticBehavior(){
        for (m in ClickMode.entries) {
            val step=nav.copy(clicks=ClickPlan(mode=m,count=5))
            assertFalse(step.navigationRetryEnabled())
            assertTrue(step.clickSummary(true).startsWith(m.title))
        }
    }
    @Test fun singleTapAndNoResultAreNeverImplicitRetries(){
        assertFalse(nav.copy(verifyResult=false).navigationRetryEnabled())
        assertFalse(nav.copy(text="其他入口").navigationRetryEnabled())
        assertEquals("只点一次",nav.copy(clicks=ClickPlan()).clickSummary(true))
    }
}
