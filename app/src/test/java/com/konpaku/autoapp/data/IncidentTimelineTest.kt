package com.konpaku.autoapp.data

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class IncidentTimelineTest {
    @get:Rule val tmp = TemporaryFolder()
    private val script=Script(Game("example.test","示例"),"示例",listOf(Step("入口")))
    private val strip=IncidentTimeline()
    private val roi=Region(10,20,80,90)
    private val bytes=byteArrayOf(2,4,6)

    @Test fun samplesAreBoundToOneFailureAndKeepTapCoordinates() {
        val store=Store(tmp.root)
        strip.observe(100,1,IncidentPhase.LOOKUP,roi,bytes)
        strip.sent(250,1,23,34)
        strip.observe(300,1,IncidentPhase.VERIFY,roi,bytes)
        store.failure(script,1,"超时",bytes,strip.encode(600))
        val record=Reports.latest(store,script)!!
        val frames=store.incidentFrames(script,record)
        assertEquals(listOf(500L,350L,300L),frames.map { it.mark.time })
        assertEquals(23,frames[1].mark.x)
        assertEquals(roi,frames.first().mark.region)
        assertTrue(store.incidentFrames(script,record.copy(startedAt=record.startedAt+1)).isEmpty())
        assertTrue(store.incidentFrames(script,record.copy(failureImage="failure.jpg")).isEmpty())
        store.file(script,"incidents").resolve(record.failureImage+".bin").writeBytes(bytes)
        assertTrue(store.incidentFrames(script,record).isEmpty())
    }

    @Test fun privateOrExpiredFramesDoNotSurvive() {
        strip.observe(10,1,IncidentPhase.LOOKUP,roi,bytes)
        assertNull(strip.encode(11_000))
        strip.observe(12000,1,IncidentPhase.LOOKUP,roi,bytes)
        strip.clear()
        strip.sent(12200,1,1,2)
        assertNull(strip.encode(12300))
        val store=Store(tmp.root)
        store.failure(script,1,"人工接管",null,bytes)
        assertFalse(store.file(script,"incidents").exists())
    }

    @Test fun largeScreensAndLongRunsStayBounded() {
        val data=ByteArray(512*1024)
        repeat(100) { strip.observe(it*700L,1,IncidentPhase.LOOKUP,roi,data) }
        val store=Store(tmp.root)
        store.failure(script,1,"超时",bytes,strip.encode(70000))
        val series=store.incidentFrames(script,Reports.latest(store,script)!!)
        assertEquals(6,series.size)
        val folder=store.file(script,"incidents")
        repeat(12) { n ->
            store.file(script,"failure-$n.jpg").writeBytes(bytes)
            folder.resolve("failure-$n.jpg.bin").writeBytes(bytes)
        }
        store.trimIncidents(script)
        assertEquals(6,folder.listFiles()!!.size)
    }
}
