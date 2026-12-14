package com.konpaku.autoapp

import org.junit.Assert.*
import org.junit.Test

class PowerPolicyTest {
    private val history = PowerHistory()
    private fun sample(minute: Int, percent:Int?, temperature:Int?=300, plugged:Boolean=false, hot:Boolean=false) =
        history.update(minute * 60_000L,PowerReading(percent,temperature,plugged,hot),15,42)

    @Test fun noSpuriousAlarmFromUnknownReadingsOrLowWhileCharging() {
        assertEquals("",sample(0,null,null).message)
        assertFalse(sample(1,-1).low)
        assertFalse(sample(2,5,plugged=true).low)
        assertTrue(sample(3,15).low)
        assertFalse(sample(4,16).low)
    }

    @Test fun systemHeatOrBatteryHeatTriggersAnIndependentAlert() {
        assertTrue(sample(0,100,420,plugged=true).hot)
        assertFalse(sample(1,100,419).hot)
        assertTrue(sample(2,null,null,hot=true).hot)
        val alert = sample(3,13,435)
        assertTrue(alert.low && alert.hot)
        assertTrue(alert.message.contains("温度"))
        assertTrue(alert.message.contains("电量"))
    }

    @Test fun rapidDrainNeedsTenMinutesOfUninterruptedData() {
        repeat(10) { assertFalse(sample(it,80 - it / 2).draining) }
        assertTrue(sample(10,75).draining)
        assertFalse(sample(11,75,plugged=true).draining)
        assertEquals(0,history.sampleCount)
        assertFalse(sample(12,70).draining)
        assertFalse(sample(25,64).draining)
        assertEquals(1,history.sampleCount)
        assertFalse(sample(0,60).draining)
    }

    @Test fun batteryHistoryStaysBoundedAcrossThirtyDaysOfSyntheticReadings() {
        repeat(30*24*60) { minute ->
            val alert = sample(minute,85 - (minute % 600)/10)
            assertFalse(alert.draining)
            assertTrue(history.sampleCount <= 12)
        }
    }

    @Test fun longSearchBacksOffWithoutDelayingClickVerificationOrDeadline() {
        val pace = ObservationPace()
        assertEquals(240L,pace.delayMs(true,false,20_000))
        assertEquals(900L,pace.delayMs(true,true,20_000))
        repeat(100_000) { assertTrue(pace.delayMs(true,false,10_000) in 240L..720L) }
        assertEquals(720L,pace.delayMs(true,false,10_000))
        assertEquals(240L,pace.delayMs(true,false,10_000,verifying=true))
        assertEquals(240L,pace.delayMs(false,true,10_000))
        assertEquals(240L,pace.delayMs(true,true,2_000))
        assertEquals(100L,pace.delayMs(true,true,100))
        assertEquals(0L,pace.delayMs(true,true,-1))
    }
}
