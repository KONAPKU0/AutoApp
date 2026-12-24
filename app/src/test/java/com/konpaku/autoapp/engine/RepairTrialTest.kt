package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RepairTrialTest {
    @get:Rule val temp = TemporaryFolder()
    private val step = Step("菜单图标",Kind.TAP_IMAGE,60,60,image="i.png",before="b.png",after="a.png",
        templateBox=Region(32,32,88,88),region=Region(24,24,96,96),outcome=Outcome("目标页"))
    private val script = Script(Game("example.demo","Demo"),"test",listOf(step))
    private val mask = Enhancement(weighted=true,mask=MaskGrid.excluding(
        BooleanArray(MaskGrid.WIDTH * MaskGrid.HEIGHT) { it % 8 == 0 }).encode())

    @Test fun noManualConsequentialOrInconclusiveTrial() {
        assertTrue(step.allowsMaskTrial())
        for (name in listOf("確認", "删除", "派遣", "抽卡", "领取", "使用体力", "購入", "受取", "Collect", "Spend gems"))
            assertFalse(name,step.copy(name=name).allowsMaskTrial())
        assertFalse(step.copy(manual=true).allowsMaskTrial())
        assertFalse(step.copy(after="").allowsMaskTrial())
        assertFalse(step.copy(after=step.before).allowsMaskTrial())
        assertFalse(step.copy(outcome=Outcome("领取")).allowsMaskTrial())
        assertFalse(step.copy(outcome=Outcome("Loading...")).allowsMaskTrial())
        for (word in listOf("Loading...", "主页|Connecting", "OK|HOME", "通信中|戻る", "受取|菜单")) {
            assertFalse(word,step.copy(outcome=Outcome(word,image="end.png")).allowsMaskTrial())
            assertFalse(word,step.copy(outcome=Outcome(word)).allowsMaskTrial())
        }
        assertTrue(step.copy(outcome=Outcome("Tasks|任务",image="end.png")).allowsMaskTrial())
        assertFalse(step.copy(enhance=mask).allowsMaskTrial())
        assertFalse(step.copy(onTimeout=TimeoutAction.SKIP_STEP).allowsMaskTrial())
        assertFalse(mask.copy(contrast=110).isTrialMask())
        assertFalse(mask.copy(edges=true,iconGray=true).isTrialMask())
    }

    @Test fun noCommitBeforeSuccessAndFailedReuseDoesNotResurrect() {
        val store = Store(temp.root)
        val pending = requireNotNull(store.reserveMaskTrial(script,0,"key",null))
        assertNull(store.maskTrials(script).single().mask)
        assertNull(store.reserveMaskTrial(script,0,"key",pending))
        assertFalse(store.confirmMaskTrial(script,pending,Enhancement()))
        assertTrue(store.confirmMaskTrial(script,pending,mask))
        assertFalse(store.confirmMaskTrial(script,pending,mask))
        val verified = store.maskTrials(script).single()
        assertEquals(1,verified.successes)
        assertEquals(mask,verified.mask)
        val second = requireNotNull(store.reserveMaskTrial(script,0,"key",verified))
        assertNotEquals(pending.token,second.token)
        val restarted = Store(temp.root)
        assertNull(restarted.maskTrials(script).single().mask)
        assertNull(restarted.reserveMaskTrial(script,0,"key",verified))
        assertFalse(restarted.confirmMaskTrial(script,pending,mask))
        assertNull(restarted.recalledIcon(script,step))
    }

    @Test fun revokeBlocksAutomaticRetryAndReenableStartsFresh() {
        val store = Store(temp.root)
        val first = requireNotNull(store.reserveMaskTrial(script,0,"key",null))
        assertTrue(store.confirmMaskTrial(script,first,mask))
        val verified = store.maskTrials(script).single()
        assertTrue(store.changeMaskTrial(script,verified))
        val veto = store.maskTrials(script).single()
        assertTrue(veto.revoked)
        assertNull(store.reserveMaskTrial(script,0,"key",veto))
        assertFalse(store.changeMaskTrial(script,verified))
        assertTrue(store.changeMaskTrial(script,veto))
        val fresh = requireNotNull(store.reserveMaskTrial(script,0,"key",null))
        assertEquals(0,fresh.successes)
        assertFalse(store.confirmMaskTrial(script,first,mask))
        store.clearIconMemory(script)
        assertFalse(store.confirmMaskTrial(script,fresh,mask))
    }

    @Test fun changingAssetContentsVersionOrStepCannotReuseReceipt() {
        val store = Store(temp.root)
        for (image in listOf("i.png","b.png","a.png")) store.file(script,image).writeBytes(byteArrayOf(3,4))
        val key = store.maskTrialKey(script,0,1)
        assertNotEquals(key,store.maskTrialKey(script,0,2))
        assertNotEquals(key,store.maskTrialKey(script.copy(steps=listOf(step.copy(x=61))),0,1))
        val file = store.file(script,"a.png")
        val stamp = file.lastModified()
        file.writeBytes(byteArrayOf(4,3))
        file.setLastModified(stamp)
        assertNotEquals(key,store.maskTrialKey(script,0,1))
    }
}
