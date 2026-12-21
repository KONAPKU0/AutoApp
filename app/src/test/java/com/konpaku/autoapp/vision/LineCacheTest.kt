package com.konpaku.autoapp.vision

import org.junit.Assert.*
import org.junit.Test

class LineCacheTest {
    private val cache = LineCache(512)
    private var inferences = 0

    private fun line(x:Int=0,w:Int=8,h:Int=8,last:Int=0, valid:Boolean=true) =
        cache.recognize(x,20,w,h,{ bytes ->
            bytes[bytes.lastIndex]=last.toByte()
            valid
        }) { "标记 ${++inferences}" to .9f }

    @Test fun exactReuseStillInvalidatesAOneByteOrGeometryChange() {
        val first = line()
        assertEquals(first,line())
        assertEquals(1,inferences)
        assertNotEquals(first,line(last=1))
        assertNotEquals(first,line(x=5))
        assertNotEquals(first,line(w=4,h=16))
        assertEquals(4,inferences)
    }

    @Test fun unreadableAndOversizedPatchesAlwaysRunInference() {
        val first = line()
        assertNotEquals(first,line(valid=false))
        assertNotEquals(line(w=64),line(w=64))
        assertEquals(1,cache.size)
        cache.clear()
        assertEquals(0,cache.used)
        assertNotEquals(first,line())
    }

    @Test fun boundedOverAHundredThousandChangingLines() {
        repeat(100_000) { index ->
            line(index%300,last=index)
            assertTrue(cache.used <= 512)
            assertTrue(cache.size<=2)
        }
        assertEquals(100_000,inferences)
        assertEquals(384,cache.used)
        cache.clear()
        assertEquals(0,cache.size)
        assertEquals(0,cache.used)
    }

    @Test fun steadyFramesReuseOnlyTemporaryStorageAndNeverMutateEvidence() {
        val buffers=java.util.IdentityHashMap<ByteArray,Boolean>()
        fun readLine(value:Int) = cache.recognize(1,2,8,8,{ data ->
            buffers[data] = true
            data[0]=value.toByte()
            true
        }) { "test" to (++inferences).toFloat() }
        val first=readLine(1)
        repeat(10_000) { assertEquals(first,readLine(1)) }
        assertEquals(2,buffers.size)
        assertNotEquals(first,readLine(2))
        assertNotEquals(first,readLine(1))
        assertEquals(3,inferences)
        cache.clear()
        assertEquals(0,cache.used)
    }
}
