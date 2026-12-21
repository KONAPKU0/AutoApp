package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Test

class FeedbackTest {
    private val area=Region(20,12,160,58)
    private val mode=Step("切换",Kind.TAP_TEXT,text="手動",region=area,outcome=Outcome(text="自動",region=area))
    @Test fun explicitScopedTransitionsOnly() {
        assertTrue(mode.modeChange())
        assertFalse(mode.navigationTarget())
        assertFalse(mode.copy(region=null).modeChange())
        assertFalse(mode.copy(text="手動|购买").modeChange())
        assertFalse(mode.copy(image="a.png").modeChange())
        assertFalse(mode.copy(verifyResult=false).modeChange())
        assertFalse(mode.copy(outcome=Outcome("自動",region=Region(90,10,180,40))).modeChange())
        assertFalse(mode.copy(text="领取").modeChange())
    }
    @Test fun destinationsAreDescriptionsButNeverOcrExemptions() {
        assertFalse(Safety.blockedDescription("返回并验证主页"))
        assertTrue(Safety.blocked("验证主页"))
        for(s in listOf("身份验证","验证主页后购买","安全验证","支付","验证码"))
            assertTrue(s,Safety.blockedDescription(s))
    }
}
