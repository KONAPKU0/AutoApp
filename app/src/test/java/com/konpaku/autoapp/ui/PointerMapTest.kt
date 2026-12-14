package com.konpaku.autoapp.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PointerMapTest {
    @Test fun contactsRemainIndependent() {
        val p = PointerMap()
        assertEquals(0,p.slot(12,0))
        assertEquals(1,p.slot(2,0))
        assertEquals(0,p.slot(12,1))
        assertEquals(1,p.slot(2,2))
        assertEquals(0,p.slot(4,0))
        p.clear()
        assertEquals(-1,p.slot(2,1))
        assertEquals(0,p.slot(9,0))
    }
    @Test fun surfaceClampsEdgeDrags() {
        assertEquals(0,mapPixel(-12f,640,1280))
        assertEquals(640,mapPixel(320f,640,1280))
        assertEquals(1279,mapPixel(640f,640,1280))
        assertEquals(719,mapPixel(361f,360,720))
    }
}
