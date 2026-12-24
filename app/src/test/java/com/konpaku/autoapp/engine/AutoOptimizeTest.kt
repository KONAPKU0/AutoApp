package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AutoOptimizeTest {
    @get:Rule val temp = TemporaryFolder()
    private val step = Step("图标",Kind.TAP_IMAGE,62,64,image="icon.png",before="before.jpg",after="after.jpg",
        templateBox=Region(32,32,88,88),region=Region(24,24,96,96),outcome=Outcome("页面"))
    private val script = Script(Game("test.demo","Demo"),"Flow",listOf(step))
    private val mask = Enhancement(weighted=true,mask=MaskGrid.excluding(
        BooleanArray(MaskGrid.WIDTH * MaskGrid.HEIGHT) { it % 8 == 0 }).encode())

    private fun storage(): Store = Store(temp.root).also { store ->
        for (name in listOf("icon.png","before.jpg","after.jpg"))
            store.file(script,name).writeBytes(byteArrayOf(1,2,3))
    }

    @Test fun acceptsDifferentBackgroundsOnlyAndKeepsLatestHoldout() {
        val first=IntArray(12) { 110 }
        val second=IntArray(12) { 146 }
        val saved=listOf(first,second)
        assertFalse(newBackground(IntArray(12) { 142 },saved))
        assertFalse(newBackground(first,saved))
        assertTrue(newBackground(IntArray(12) { 115 },saved))
        assertEquals(listOf(0,2,1),representativeIcons(listOf(IntArray(12) { 119 }) + saved))
    }

    @Test fun optOutHandDrawnAndUnverifiableTargetsAreNeverPrepared() {
        assertTrue(step.eligibleForOptimization())
        assertFalse(step.copy(verifyResult=false).eligibleForOptimization())
        assertFalse(step.copy(after="").eligibleForOptimization())
        assertFalse(step.copy(enhance=mask.copy(weighted=false)).eligibleForOptimization())
        assertFalse(step.copy(enhance=mask.copy(autoMaskDisabled=true)).eligibleForOptimization())
        assertFalse(step.copy(outcome=Outcome("标题",sense=ResultSense.DISAPPEARS)).eligibleForOptimization())
        assertFalse(step.copy(outcome=Outcome("标题",more=listOf(Outcome("入口")))).eligibleForOptimization())
    }

    @Test fun aPreparedCandidateRequiresSamplesImprovementAndNegativeEvidence() {
        val store = storage()
        val key=store.maskTrialKey(script,0,5)
        assertFalse(store.prepareOptimization(script,0,key,mask,2,1,90,95))
        assertFalse(store.prepareOptimization(script,0,key,mask,3,0,90,95))
        assertFalse(store.prepareOptimization(script,0,key,mask,3,1,95,95))
        assertTrue(store.prepareOptimization(script,0,key,mask,3,1,90,95))
        assertNull(store.optimizedIcon(script,0,step,5))
        val entry = store.maskTrials(script).single()
        assertTrue(entry.optimized)
        assertEquals(0,entry.successes)
        assertTrue(store.changeMaskTrial(script,entry))
        assertFalse(store.prepareOptimization(script,0,key,mask,3,1,90,95))
    }

    @Test fun anInterruptedAttemptDisablesTheOverlayWithoutChangingTheScript() {
        val store=storage()
        val key=store.maskTrialKey(script,0,5)
        assertTrue(store.prepareOptimization(script,0,key,mask,3,1,90,98))
        val prepared=OptimizedIcon(script,store.maskTrials(script).single(),5)
        val lease=requireNotNull(prepared.reserve(store))
        assertNull(prepared.reserve(store))
        assertTrue(lease.confirm(store))
        val approved=store.maskTrials(script).single()
        assertEquals(1,approved.successes)
        assertEquals(98,approved.improved)
        assertNotNull(OptimizedIcon(script,approved,5).reserve(store))
        val afterRestart = Store(temp.root)
        assertNull(afterRestart.maskTrials(script).single().mask)
        assertFalse(lease.confirm(afterRestart))
        assertFalse(afterRestart.prepareOptimization(script,0,key,mask,3,1,93,99))
        assertEquals(Enhancement(),script.steps.first().enhance)
        assertNull(afterRestart.recalledIcon(script,step))
    }

    @Test fun changedNegativeInvalidatesAPreparedProfile() {
        val store=storage()
        val group=ImageGroup(requireNotNull(step.templateBox),negative=listOf("other.png"))
        val withNegative=script.copy(steps=listOf(step.copy(imageGroup=group)))
        val file=store.file(withNegative,"other.png")
        file.writeBytes(byteArrayOf(0,1))
        val key=store.maskTrialKey(withNegative,0,2)
        file.writeBytes(byteArrayOf(1,0))
        assertNotEquals(key,store.maskTrialKey(withNegative,0,2))
    }
}
