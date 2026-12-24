package com.konpaku.autoapp.ui

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class IconLearningTest {
    @get:Rule val cache = TemporaryFolder()
    private val game=Game("demo.app","Demo")
    private val step=Step("icon",before="source.jpg")
    private val script=Script(game,"Demo",listOf(step))

    @Test fun keepOriginalBoxAndClampMovedTapToImageEdges() {
        val box = Region(25,45,125,95)
        assertEquals(box,learnBox(game,box,30,60))
        assertEquals(Region(1180,670,1280,720),learnBox(game,box,1279,719))
        assertEquals(Region(0,0,72,72),learnBox(game,null,0,0))
        assertTrue(runCatching { learnBox(game,null,1280,0) }.isFailure)
    }
    @Test fun restartKeepsAtMostTwoWitnessesWithoutCrossingScriptsOrFrames() {
        Store(cache.root).reviewSamples.remember(script,step,listOf(byteArrayOf(1),byteArrayOf(2),byteArrayOf(3)))
        val fresh=Store(cache.root).reviewSamples
        assertEquals(listOf(1,2),fresh.forStep(script,step).map { it.single().toInt() })
        assertTrue(fresh.forStep(script.copy(id="another"),step).isEmpty())
        assertTrue(fresh.forStep(script,step.copy(before="other.jpg")).isEmpty())
        assertTrue(fresh.forStep(script.copy(game=game.copy(width=720)),step).isEmpty())
        fresh.remember(script,step,emptyList())
        assertTrue(Store(cache.root).reviewSamples.forStep(script,step).isEmpty())
    }
    @Test fun corruptedAndOversizedWitnessesAreCacheMisses() {
        val store=Store(cache.root)
        store.reviewSamples.remember(script,step,listOf(byteArrayOf(1,2,3)))
        store.iconDirectory(script).walkTopDown().single { it.extension=="bin" }.writeBytes(
            byteArrayOf(0,0,0,1,127,-1,-1,-1))
        assertTrue(Store(cache.root).reviewSamples.forStep(script,step).isEmpty())
        ReviewSamples(32,store,8).remember(script,step,listOf(byteArrayOf(1,2)))
        assertTrue(Store(cache.root).reviewSamples.forStep(script,step).isEmpty())
    }
}
