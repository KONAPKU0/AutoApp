package com.konpaku.autoapp.data

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class RunPathTest {
    private fun sample(at:Int, detail:String) = listOf("$at\t1\t2\tIF\t条件","$at\t1\t2\tBRANCH\t$detail")
    @Test fun firstDifferentBranchIgnoresTimeAndProgressNoise() {
        val old=readPath(sample(10,"A"))
        val now=readPath(listOf("malformed")+sample(30,"B"))
        val path=RunPath(now,old)
        assertEquals(2,now.size)
        assertTrue(path.divergence!!.contains("上次核实「A」"))
        assertNull(RunPath(old,now).divergence)
        assertTrue(RunPath(readPath(sample(12,"A")+"12\t1\t2\tRESULT\t等待"),old).divergence!!.contains("一致"))
        assertTrue(path.diagnosis(Track(listOf(Observation(AttemptResult.RESULT_MISS)))).contains("避免重复点击"))
    }
    @Test fun failureDoesNotOverwriteVerifiedBaselineOrLeakToOtherScripts() {
        val root=Files.createTempDirectory("runpath").toFile()
        try {
            val store=Store(root)
            val script=Script(Game("demo","Example"),"test",listOf(Step("stop",Kind.STOP)))
            store.saveTrace(script,sample(10,"A"),true)
            store.saveTrace(script,sample(20,"B")+"21\t1\t2\tISSUE\t未确认",true)
            val state=store.runPath(script)
            assertEquals("A",state.verified.last().text)
            assertEquals("ISSUE",state.entries.last().type)
            store.failure(script,2,"中断",null,trace=sample(20,"B"))
            val incident=Reports.latest(store,script)!!
            store.saveTrace(script,sample(40,"D"))
            assertEquals("B",store.runPath(script,incident).entries.last().text)
            assertTrue(store.runPath(script,incident.copy(step=1)).entries.isEmpty())
            assertTrue(RunPath(readPath(listOf("19\t1\t0\tRESUME\t恢复")+sample(20,"B")),
                state.verified).divergence!!.contains("断点"))
            assertTrue(store.runPath(script.copy(id=java.util.UUID.randomUUID().toString())).entries.isEmpty())
        } finally { root.deleteRecursively() }
    }
}
