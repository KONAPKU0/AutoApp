package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Test

class RealSectionTest {
    private val tap=Step("目标",Kind.TAP_IMAGE, image="test.png",threshold=.88f)
    private val script=Script(Game("example.test","样例"),"脚本",listOf(tap))
    @Test fun onlyOptedInRangesPermitRepeatedDispatch() {
        for(real in listOf(false,true)) {
            val debug=DebugRun(script,emptySet(),0,TrialSection(0,0,real=real))
            debug.enter(0,tap,null,false)
            debug.dispatch()
            assertEquals(real,runCatching { debug.dispatch() }.isSuccess)
            assertFalse(debug.point!!.canSkip)
        }
    }
    @Test fun batchSettingsOnlyChangeApplicableFields() {
        val picture=tap.bulkSettings(55,4500,93,true)
        assertEquals(.93f,picture.threshold,0f)
        assertEquals(tap.fuzzy,picture.fuzzy)
        val word=tap.copy(kind=Kind.WAIT_TEXT,fuzzy=false).bulkSettings(null,null,94,true)
        assertTrue(word.fuzzy)
        assertEquals(.88f,word.threshold,0f)
        assertEquals(tap,tap.bulkSettings(null,null,null,null))
        assertTrue(runCatching { tap.bulkSettings(null,null,49,null) }.isFailure)
    }
}
