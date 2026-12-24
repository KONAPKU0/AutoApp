package com.konpaku.autoapp.data

import org.junit.Assert.*
import org.junit.Test

class RunInsightsTest {
    private val ok=TaskRecord("r","2026-04-05","sample.pkg","测试","p","流程","a","s","演示",1,
        TaskState.VERIFIED,1,2,step=3,detail=TaskDetail.AUTOMATIC)
    @Test fun summariesSeparateEarlierSuccessFromOptionalSkips() {
        val old=ok.copy(state=TaskState.SKIPPED,reason="本周期已验证")
        val skip=old.copy(reason="超时",detail=TaskDetail.OPTIONAL)
        assertEquals("自动完成 1 · 此前已完成 1 · 超时跳过 1",listOf(ok,old,skip).batchCaption())
        assertEquals("此前已完成",old.outcomeText("跳过"))
    }
    @Test fun layoutHintNeedsRepeatedMissesAfterEarlierSuccessInSameVersion() {
        val hit=Observation(AttemptResult.VERIFIED,version=2)
        val miss=Observation(AttemptResult.TARGET_MISS,version=2)
        val rows=listOf(hit,hit,miss,miss)
        assertTrue(Track(rows).changedOnSameVersion(2))
        assertFalse(Track(rows).changedOnSameVersion(3))
        assertFalse(Track(rows+hit).changedOnSameVersion(2))
        assertFalse(Track(listOf(miss,miss,miss,miss)).changedOnSameVersion(2))
    }
    @Test fun groupingRespectsSlotsAndLaterSuccess() {
        val fail=ok.copy(state=TaskState.FAILED)
        val groups=listOf(fail,fail.copy(updatedAt=3),fail.copy(partId="b"),ok.copy(updatedAt=4)).incidentGroups()
        assertEquals(2,groups.size)
        assertFalse(groups.first().resolved)
        assertTrue(groups.last().resolved)
        assertEquals(2,groups.last().count)
    }
}
