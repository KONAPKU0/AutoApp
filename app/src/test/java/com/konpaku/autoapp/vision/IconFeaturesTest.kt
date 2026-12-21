package com.konpaku.autoapp.vision

import com.konpaku.autoapp.data.Enhancement
import com.konpaku.autoapp.data.MaskGrid
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class IconFeaturesTest {
    private val width = MaskGrid.WIDTH
    private val height = MaskGrid.HEIGHT
    private fun icon(background: Int) = IntArray(width * height) { i ->
        val x = i % width - 64
        val y = i / width - 32
        when {
            x !in -28..28 || y !in -26..26 -> background
            x in -14..12 && y in -9..7 -> 0xffec32
            x + y in 0..7 -> 0xd6daea
            else -> 0x2333ab
        }
    }

    @Test fun followsTheShapeAndDiscardsMovingBackgroundWithoutErasingAnExistingBrushMark() {
        val source = icon(0x221105)
        val other = icon(0x535975)
        val features = IconFeatures(width, height, source)
        val previous = MaskGrid.empty.rectangle(.5f, .4f, .55f, .5f)
        val masks = features.masks(listOf(other), previous)
        assertTrue(masks.isNotEmpty())
        for (mask in masks) {
            assertTrue(mask.usable)
            assertTrue(mask.masked(0))
            assertTrue(mask.masked(29 * width + 66))
            assertFalse(mask.masked(32 * width + 76))
        }
    }

    @Test fun localAlignmentUsesShapeWithoutDependingOnWholePageColor() {
        val features = IconFeatures(width, height, icon(0x221105))
        val stride = width + 12
        val other = IntArray((height + 12) * stride) { 0xa09941 }
        icon(0xa09941).forEachIndexed { i, px -> other[(i/width+3)*stride+i%width+9] = px }
        assertEquals(9 to 3, features.align(other, stride, 6, 6))
        assertNull(features.align(IntArray(other.size), stride, 6, 6))
    }

    @Test fun staticShapeGetsContourSupportButFlatScreensNeverBecomeIcons() {
        val features = IconFeatures(width, height, icon(0x020202))
        val mask = features.masks(emptyList(), MaskGrid.empty).single()
        assertTrue(mask.covered > 0 && mask.usable)
        assertFalse(IconFeatures(width, height, IntArray(width*height)).distinct)
        assertEquals(emptyList<MaskGrid>(), features.masks(listOf(IntArray(width*height){0xcc43fe}), MaskGrid.empty))
    }

    @Test fun originalEnhancementAndOcrAreUnaffected() {
        assertEquals(Enhancement(), Json.decodeFromString<Enhancement>("{}"))
        val p = Enhancement(weighted = true, edges = true, autoMaskDisabled = true)
        assertTrue(p.imageActive)
        assertFalse(p.filtersActive)
        assertEquals(Enhancement(autoMaskDisabled = true), p.withoutAutoMask())
    }

    @Test fun solidGlyphRequiresStableContourOnBothAxes() {
        fun glyph(bg: Int) = IntArray(width * height) {
            if (it % width in 27..98 && it / width in 12..54) 0xf7f7f7 else bg
        }
        val features = IconFeatures(width, height, glyph(0))
        assertTrue(features.masks(listOf(glyph(0x703070)), MaskGrid.empty).single().usable)
        assertTrue(features.masks(listOf(glyph(0xf7f7f7)), MaskGrid.empty).isEmpty())
    }
}
