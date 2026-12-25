package com.konpaku.autoapp.device

import org.junit.Assert.*
import org.junit.Test

class FrameStampTest {
    @Test fun rereadingCachedPixelsAndRebuildingDisplayAreNotIndependentEvidence() {
        val original = FrameStamp(1,41,200)
        assertTrue(original.follows(null))
        assertFalse(original.copy(arrivedMs=650).follows(original))
        assertFalse(original.copy(session=2,number=42).follows(original))
        assertFalse(original.copy(number=40).follows(original))
        assertTrue(original.copy(number=42).follows(original))
    }
}
