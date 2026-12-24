package com.konpaku.autoapp.vision

import com.konpaku.autoapp.data.MaskGrid
import org.junit.Assert.*
import org.junit.Test

class HeatmapTest {
    @Test fun twoEqualTargetsSurviveSuppressionButNearbyGradientsDoNot() {
        val surface = floatArrayOf(0f,.98f,.97f,.91f,0f,.98f,.94f,.03f)
        val view = Heatmap.fromScores(surface,8,1,2,2)
        assertEquals(listOf(1,5),view.peaks.map { it.x })
        assertEquals(0f,requireNotNull(view.gap),.0001f)
        assertEquals(0,view.argb.last())
        assertNotEquals(0,view.argb[1])
        assertEquals(.97f,surface[2],0f)
    }

    @Test fun enlargedResponsePreservesPeakAndReportsNativeCoordinates() {
        val surface = FloatArray(7*5)
        surface[7*3+5] = .82f
        surface[7*3+6] = .3f
        val heat = Heatmap.fromScores(surface,7,2,2,2)
        assertEquals(4,heat.width)
        assertEquals(3,heat.height)
        assertEquals(HeatPeak(3,2,.82f),heat.peaks.single())
        assertEquals(0xff3828,heat.argb.last() and 0xffffff)
    }

    @Test fun invalidAndFlatResponsesNeverBecomeHeatPeaks() {
        val view = Heatmap.fromScores(floatArrayOf(-1f,0f,Float.NaN,Float.POSITIVE_INFINITY,1.43f),5,1,2,2)
        assertTrue(view.peaks.isEmpty())
        assertTrue(view.argb.all { it == 0 })
    }

    @Test fun maskPrefersDistinctMeasurementsWhenAgreementIsNearlyEqual() {
        assertTrue(maskQuality(listOf(.98f,.98f),.19f) > maskQuality(listOf(.99f,.99f),.056f))
        assertTrue(maskQuality(listOf(.98f,.98f),.06f) > maskQuality(listOf(.90f,.9f),.50f))
    }

    @Test fun lowContrastRimNeedsTwoIndependentChangesNextToMotion() {
        val w = MaskGrid.WIDTH
        val frame = IntArray(w*MaskGrid.HEIGHT) { i ->
            if (i%w < 30) 0 else if ((i/w+i%w)%9 < 4) 0xf1bf64 else 0x434683
        }
        fun sample(color: Int, rim: Int) = IntArray(frame.size) { i ->
            when (i%w) { in 0..28 -> color; 29 -> rim; else -> frame[i] }
        }
        val features = IconFeatures(w,MaskGrid.HEIGHT,frame)
        val other = sample(0x878787,0x101010)
        val extra = sample(0x4c4c4c,0x141414)
        val masks = features.masks(listOf(other,extra),MaskGrid.empty)
        assertTrue(masks.any { it.masked(29) })
        assertFalse(masks.first().masked(29))
        assertTrue(masks.all { it.masked(28) && it.usable })
        assertTrue(features.masks(listOf(other),MaskGrid.empty).none { it.masked(29) })
    }
}
