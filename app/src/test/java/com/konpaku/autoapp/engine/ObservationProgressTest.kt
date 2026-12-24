package com.konpaku.autoapp.engine

import org.junit.Assert.*
import org.junit.Test

class ObservationProgressTest {
    @Test fun reportsCompletedScansOnlyAndThrottlesLongWaits() {
        val check = ObservationProgress(100)
        assertNull(check.observed(101,loading=false,sawTarget=false,verifying=false))
        assertNull(check.observed(5099,false,false,false))
        assertEquals("查找目标 · 已检查 3 次",check.observed(5100,false,false,false))
        assertNull(check.observed(5400,true,false,false))
        assertEquals("等待加载结束 · 已检查 5 次", check.observed(24100,true,true,true))
        assertNull(check.observed(24101,false,true,false))
        assertEquals("曾发现目标，等待稳定 · 已检查 7 次",check.observed(29100,false,true,false))
        assertEquals("核对点击结果 · 已检查 8 次",check.observed(34100,false,true,true))
    }
}
