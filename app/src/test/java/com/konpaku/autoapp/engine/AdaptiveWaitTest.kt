package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AdaptiveWaitTest {
    @get:Rule val temp = TemporaryFolder()
    private val wait = Step("条件", Kind.WAIT_TEXT, text="Ready")
    private val tap = Step("前往", Kind.TAP_TEXT, text="Tasks", outcome=Outcome("Ready"))
    private val success = Observation(AttemptResult.VERIFIED,lookup=9000,confirm=3000,version=1)

    @Test fun neverExtendsInteractionsOrControlFlow() {
        fun limit(step: Step, verifying: Boolean = false) =
            step.extraWaitLimit(10, FailureMode.PAUSE, verifying)
        assertEquals(10000L,limit(wait))
        assertEquals(10000L,limit(wait.copy(kind=Kind.WAIT_IMAGE,image="wait.png",text="")))
        assertEquals(10000L,limit(tap,true))
        for (kind in Kind.entries.filterNot { it in setOf(Kind.WAIT_TEXT,Kind.WAIT_IMAGE) })
            assertEquals(0L,limit(tap.copy(kind=kind)))
        assertEquals(0L,limit(tap.copy(verifyResult=false),true))
        assertEquals(0L,limit(tap.copy(otherwiseText="Complete"),true))
        assertEquals(0L,limit(tap.copy(otherwiseImage="done.png"),true))
        assertEquals(0L,limit(wait.copy(text="Ready|Loading...")))
        assertEquals(0L,limit(wait.copy(lostJump=true)))
        val box = Region(0,0,75,40)
        assertEquals(0L,limit(tap.copy(text="手動",region=box,outcome=Outcome(text="自動",region=box)),true))
        for (policy in TimeoutAction.entries.filter { it.skips || it == TimeoutAction.STOP }) {
            assertEquals(0L,limit(wait.copy(onTimeout=policy)))
            assertEquals(0L,limit(tap.copy(onTimeout=policy),true))
        }
        for (mode in listOf(FailureMode.HOME_SKIP, FailureMode.STOP))
            assertEquals(0L,wait.extraWaitLimit(10,mode,false))
        for (seconds in listOf(-1,0,999))
            assertEquals(0L,wait.extraWaitLimit(seconds,FailureMode.PAUSE,false))
    }

    @Test fun medianOnlyAfterRecentConsecutiveVerifiedSameVersion() {
        fun window(samples: List<Observation>) =
            AdaptiveWait(100,10_000,5000,Track(samples).typical(1,false))
        val good = listOf(success,success)
        for (other in listOf(success.copy(version=2),success.copy(result=AttemptResult.OPTIONAL),
                success.copy(result=AttemptResult.TARGET_MISS),success.copy(result=AttemptResult.RESULT_MISS))) {
            assertEquals(10_100L,window(good + other + good).deadline)
        }
        assertEquals(10_100L,window(good).deadline)
        val history = window(good + success.copy(lookup=150_000))
        assertEquals(13_600L,history.deadline)
        assertEquals(10_100L,history.pollUntil(10_099))
        assertTrue(history.dispatchAllowed(10_099))
        assertFalse(history.dispatchAllowed(10_100))
        assertTrue(history.extraPhase(10_100))
        assertFalse(history.extraPhase(10_099))
        assertEquals(13_600L,history.pollUntil(10_100))
        assertEquals(0L,history.extraUsed(9_950))
        assertEquals(400L,history.extraUsed(10_500))
        assertEquals(3_500L,history.extraUsed(18_000))
        assertTrue(history.observe(10_101,false)!!.contains("近期"))
        assertNull(history.observe(10_102,false))
    }

    @Test fun sustainedLateLoadingOnlyAndNeverSliding() {
        val window = AdaptiveWait(0,12_000,5000,0)
        listOf(1000L,2000L,3000L).forEach { window.observe(it,true) }
        assertEquals(12_000L,window.deadline)
        window.observe(7500,false)
        window.observe(8000,true)
        window.observe(8500,true)
        window.observe(9000,true)
        assertEquals(12_000L,window.deadline)
        window.observe(9500,true)
        assertEquals(17_000L,window.deadline)
        assertTrue(window.observe(12_001,true)!!.contains("持续加载"))
        repeat(20) { window.observe(12_500L+500*it,true) }
        assertEquals(17_000L,window.deadline)
        assertFalse(window.dispatchAllowed(13_000))
    }

    @Test fun missingSamplesAndLateFirstFrameCannotGrantTime() {
        val window = AdaptiveWait(0,10_000,5000,0)
        window.observe(800,true)
        window.observe(1700,true)
        window.observe(8000,true)
        window.observe(8700,false)
        window.observe(8800,true)
        window.observe(9500,true)
        window.observe(10_500,true)
        assertEquals(10_000L,window.deadline)
    }

    @Test fun sharedCapDoesNotStackAndTinyOrDisabledTimeoutIsUntouched() {
        fun deadline(timeout: Long, cap: Long): Long {
            val window = AdaptiveWait(0,timeout,cap,timeout)
            for (now in (timeout-2000)..(timeout-100) step 600) window.observe(now,true)
            return window.deadline
        }
        assertEquals(2000L,deadline(2000,20_000))
        assertEquals(10_000L,deadline(10_000,0))
        assertFalse(AdaptiveWait(0,10_000,0,9000).extraPhase(11_000))
        assertEquals(10_000L,deadline(5000,20_000))
        assertEquals(35_000L,deadline(30_000,5000))
        assertEquals(50_000L,deadline(30_000,90_000))
        assertEquals(7000L,AdaptiveWait(0,7000,5000,3000).deadline)
        assertEquals(7000L,AdaptiveWait(0,7000,5000,Long.MAX_VALUE).deadline)
    }

    @Test fun extraFramesCanVerifyButNotRetry() {
        val window = AdaptiveWait(0,4000,5000,4000)
        val watch = OutcomeWatch(0,true)
        fun inspect(now: Long, arrived: Boolean) = watch.inspect(now,arrived,
            original = !arrived && window.dispatchAllowed(now))
        assertEquals(OutcomeWatch.Decision.WAIT,inspect(2500,false))
        assertEquals(OutcomeWatch.Decision.WAIT,inspect(4200,false))
        assertEquals(OutcomeWatch.Decision.WAIT,inspect(4600,true))
        assertEquals(OutcomeWatch.Decision.VERIFIED,inspect(4900,true))
        assertEquals(0,watch.retries)
    }

    @Test fun historySeparatesPhasesVersionsAndActualAdditionalTime() {
        val script = Script(Game("example.history","Demo"),"Demo",listOf(tap))
        val store = Store(temp.newFolder())
        val book = Stability(store,script,2)
        repeat(3) { book.record(tap,AttemptResult.VERIFIED,500,6000,if (it == 2) 1700L else 0L) }
        val row = Stability(store,script,2).track(tap)
        assertEquals(Timing(500,6000,1,1,1700), row.timing(2))
        assertEquals(Timing(0,0,0,0,0),row.timing(3))
        book.record(tap,AttemptResult.RESULT_MISS,300,15_000,5000)
        val failed = book.track(tap).timing(2)
        assertEquals(2,failed.added)
        assertEquals(1,failed.passed)
        assertEquals(5000L,failed.latest)
        assertEquals(0L,failed.slowest)
    }
}
