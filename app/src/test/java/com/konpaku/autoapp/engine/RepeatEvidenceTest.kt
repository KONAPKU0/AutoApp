package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Test

class RepeatEvidenceTest {
    @Test fun selfMatchCannotEstablishReliability() {
        assertNull(RepeatEvidence(0,0).score)
        assertEquals(50, RepeatEvidence(2,1).score)
        assertFalse(RepeatEvidence(1,1,true).reliable)
        assertTrue(RepeatEvidence(2,2).reliable)
        val child = ReviewItem(0, ReviewStatus.MATCHED, "", repeat = RepeatEvidence(0,0))
        assertTrue(ReviewItem(1,ReviewStatus.MATCHED,"", children = listOf(ChildReview(true,child))).needsReview)
    }
    @Test fun preTouchWitnessesAreBoundedAndIsolated() {
        val s = Step("A", before = "a.jpg")
        val script = Script(Game("sample.app","Demo"),"Demo",listOf(s))
        val pool = ReviewSamples(8)
        pool.remember(script,s,List(4) { ByteArray(3) })
        assertEquals(2,pool.forStep(script,s).size)
        assertTrue(pool.forStep(script.copy(id = "other"),s).isEmpty())
        pool.remember(script,s.copy(before = "b.jpg"),listOf(ByteArray(5)))
        assertTrue(pool.forStep(script,s).isEmpty())
    }
}
