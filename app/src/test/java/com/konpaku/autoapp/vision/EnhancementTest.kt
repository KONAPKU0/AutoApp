package com.konpaku.autoapp.vision

import com.konpaku.autoapp.data.Binarize
import com.konpaku.autoapp.data.Enhancement
import com.konpaku.autoapp.data.MaskGrid
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class EnhancementTest {
    private val w = MaskGrid.WIDTH
    private val h = MaskGrid.HEIGHT

    @Test fun maskRoundTripDoesNotAlterEnhancement() {
        val mask = MaskGrid.empty.rectangle(1f,.75f,.5f,.25f)
        assertEquals(25,mask.percent)
        assertTrue(mask.masked(w*h/2+w-1))
        assertFalse(mask.masked(w*h/2))
        val p = Enhancement(scale=2,contrast=120,stroke=-1,gray=true,mask=mask.encode(),
            binary=Binarize.OTSU,color=0x3388ff)
        assertEquals(p,Json.decodeFromString<Enhancement>(Json.encodeToString(p)))
        assertEquals(0,MaskGrid.empty.covered)
        assertFalse(Enhancement(mask=mask.encode()).filtersActive)
    }

    @Test fun corruptOrOverlyBroadMasksAndInvalidScalesAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { Enhancement(scale=20) }
        assertThrows(IllegalArgumentException::class.java) { Enhancement(stroke=-99) }
        assertThrows(IllegalArgumentException::class.java) { Enhancement(mask="garbage") }
        assertThrows(IllegalArgumentException::class.java) {
            Enhancement(mask=MaskGrid.empty.rectangle(0f,0f,1f,1f).encode())
        }
    }

    @Test fun brushAndEraseInterpolateLongDragsWithoutHoles() {
        val stroke = MaskGrid.empty.brush(0f,.5f,1f,.5f,.08f,2f,false)
        for (x in 0 until w) assertTrue(stroke.masked(w*h/2 + x))
        val cleared = stroke.brush(.5f,.5f,.5f,.5f,.15f,2f,true)
        assertFalse(cleared.masked(w*h/2 + w/2))
        assertTrue(cleared.masked(w*h/2 + 5))
        assertEquals(stroke.encode(),cleared.union(stroke).encode())
    }

    @Test fun autoMaskIgnoresPageTransitionsAndCompressionNoise() {
        val base = IntArray(w*h)
        val wrong = IntArray(w*h) { 0xffffff }
        val noise = IntArray(w*h) { if (it%7==0) 0x777777 else 0x080808 }
        assertEquals(0,MaskGrid.changes(base,listOf(wrong,noise,base)).covered)
        val moved = base.copyOf()
        for(y in 40..45) for(x in 101..112) moved[y*w+x]=0xeeeeee
        val suggestion = MaskGrid.changes(base,listOf(noise,wrong,moved))
        assertTrue(suggestion.masked(42*w+106))
        assertFalse(suggestion.masked(42*w+60))
        assertTrue(suggestion.covered in 72..160)
    }

    @Test fun recommendationsValueCorroborationAndRejectUnrelatedWords() {
        val rows = listOf(Reading(0,"sample",.90f), Reading(0,"sample",.90f),
            Reading(2,"clear",.88f),Reading(4,"clear",.87f))
        assertEquals(2,bestReading(rows,emptyList()))
        assertEquals(0,bestReading(rows,listOf("sam")))
        assertNull(bestReading(rows,listOf("missing")))
        assertNull(bestReading(listOf(Reading(0,"bad",.55f)),emptyList()))
    }
}
