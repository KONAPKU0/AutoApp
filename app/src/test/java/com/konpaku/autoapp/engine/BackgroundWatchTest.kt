package com.konpaku.autoapp.engine

import org.junit.Assert.*
import org.junit.Test

class BackgroundWatchTest {
    @Test fun firstSampleExcludesForegroundAndPreviousPlayer() {
        val watch = BackgroundWatch()
        assertTrue(watch.sample(28000,19000,89,70).contains("读图 0 次"))
        watch.sample(31000,22000,92,73)
        val report = watch.sample(34000,25000,94,74)
        assertTrue(report.contains("读图 5 次 · 画面变化 4 次 · 调度连续"))
        assertFalse(BackgroundWatch().sample(500000,491000,94,74).contains("调度间隔"))
    }
    @Test fun returningFromSuspensionBeforeTimerFiresPreservesDelay() {
        val watch = BackgroundWatch()
        watch.sample(0,0,0,0)
        assertTrue(watch.sample(30000,29800,0,0).contains("调度间隔最长 29 秒"))
        assertTrue(watch.sample(33000,32800,1,1).contains("调度间隔"))
        val sleeping = BackgroundWatch()
        sleeping.sample(0,0,0,0)
        assertTrue(sleeping.sample(30000,3000,0,0).contains("休眠 27 秒"))
    }
    @Test fun distinguishIdenticalFramesFromIdleWaitAndCanRecover() {
        val watch = BackgroundWatch()
        for (i in 0L..5L) watch.sample(i*3000,i*3000,i,0)
        assertTrue(watch.sample(18000,18000,6,0).contains("持续相同"))
        for (i in 7L..10L) watch.sample(i*3000,i*3000,6,0)
        assertTrue(watch.sample(33000,33000,6,0).contains("未读图"))
        assertTrue(watch.sample(36000,36000,8,2).contains("调度连续"))
    }
}
