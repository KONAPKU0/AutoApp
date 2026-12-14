package com.konpaku.autoapp.data
import org.junit.Assert.*
import org.junit.Test

class ReadinessTest {
    private val a=Game("game.a","A")
    private val b=Game("game.b","B")
    @Test fun usesOnlySelectedProfilesInDisplayOrder() {
        assertEquals(listOf(a,b),listOf(a,b,a).forCheck(setOf(b.pkg,a.pkg)))
        assertEquals(listOf(b),listOf(a,b).forCheck(setOf(b.pkg)))
    }
    @Test fun unknownAndEmptySelectionsFailClosed() {
        assertThrows(IllegalArgumentException::class.java){ listOf(a).forCheck(setOf("unknown")) }
        assertThrows(IllegalArgumentException::class.java){ listOf(a).forCheck(emptySet()) }
    }
    @Test fun rejectBlankAndSingleColorSplashFrames() {
        assertFalse(imageUsable(List(100){0}))
        assertFalse(imageUsable(List(100){-1}))
        assertTrue(imageUsable(List(100){if(it%2==0)0xff9900 else 0}))
    }

    @Test fun blankOrMissingSampleInterruptsStreakEvenAfterLongLoad() {
        val valid = listOf(0,0,255,255,255)
        val readings = DisplaySamples()
        repeat(28) { readings.observe(listOf(0,0,0)) }
        assertTrue(readings.issue().contains("黑屏"))
        for (drop in listOf(null,listOf(255,255,255))) {
            repeat(2) { readings.observe(valid) }
            assertFalse(readings.ready)
            readings.observe(drop)
        }
        repeat(3) { readings.observe(valid) }
        assertTrue(readings.ready)
    }

    @Test fun failuresReportDifferentCauses() {
        val readings=DisplaySamples()
        readings.observe(null)
        assertTrue(readings.issue().contains("解码"))
        readings.observe(listOf(0,40,100,40))
        assertTrue(readings.issue().contains("1 次有效"))
        assertFalse(readings.ready)
    }
}
