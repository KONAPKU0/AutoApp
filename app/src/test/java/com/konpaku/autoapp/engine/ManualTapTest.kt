package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Test

class ManualTapTest {
    private val step = Step("测试",Kind.TAP_TEXT,text="确认",outcome=Outcome("完成"))
    private val script = Script(Game("example.app","样例"),"样例",listOf(step))

    @Test fun cannotSpendRetryTwiceOrReplayRawCoordinates() {
        val retry = ManualRetry()
        assertFalse(retry.available(step.copy(kind=Kind.TAP)))
        assertTrue(retry.available(step.copy(kind=Kind.TAP_IMAGE)))
        assertTrue(retry.available(step))
        retry.take(step)
        assertFalse(retry.available(step))
        assertTrue(runCatching { retry.take(step) }.isFailure)
        val prompt = TapPrompt(script,step,retry.available(step))
        assertFalse(prompt.allows(TapDecision.RETRY))
        assertTrue(prompt.allows(TapDecision.ACCEPT))
        assertTrue(prompt.allows(TapDecision.STEP))
        assertTrue(prompt.allows(TapDecision.SCRIPT))
        assertNotSame(prompt,TapPrompt(script,step,false))
    }

    @Test fun twoFrameCheckRequiresTheOriginalUnambiguousPositiveHit() {
        val hit = Hit(24,64)
        assertTrue(matchingRetry(hit,hit.copy(),1))
        assertFalse(matchingRetry(hit,null,0))
        assertFalse(matchingRetry(hit,hit.copy(x=90),1))
        assertFalse(matchingRetry(hit,hit.copy(positive=false),1))
        assertFalse(matchingRetry(hit,hit,2))
    }
}
