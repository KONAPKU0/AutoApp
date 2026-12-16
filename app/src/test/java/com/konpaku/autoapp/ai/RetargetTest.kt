package com.konpaku.autoapp.ai

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class RetargetTest {
    @get:Rule val dir=TemporaryFolder()
    private val game=Game("sample.game","测试")
    private val step=Step("打开任务",Kind.TAP_TEXT,text="任务",region=Region(10,10,120,80),outcome=Outcome(text="每日"))
    private val info=Diagnosis(step,true,false,target=Finding.MOVED,result=Finding.MISSING,hasFrame=true)
    private val target=Anchor(Region(500,200,600,260),.95f,"任务")
    private val old=Script(game,"样例",listOf(step))

    @Test fun uniqueMovedLabel() {
        assertEquals(target,info.chooseAnchor(game,listOf(target),null))
        assertNull(info.chooseAnchor(game,listOf(target,target.copy(confidence=.7f)),null))
        assertNull(info.chooseAnchor(game,listOf(target.copy(confidence=.8f)),null))
    }
    @Test fun unrelatedOrSensitiveMustNotSuggest() {
        listOf(info.copy(popup=true),info.copy(disconnected=true),info.copy(pending=true),info.copy(sensitive=true),
            info.copy(target=Finding.PRESENT),info.copy(result=Finding.PRESENT),info.copy(loading=true),
            info.copy(before=listOf("活动","背包"),observed=listOf("邮件")),
            info.copy(step=step.copy(text="领取")),info.copy(step=step.copy(verifyResult=false))
        ).forEach { assertFalse(it.mayRetarget()) }
        assertNull(info.chooseAnchor(game,listOf(target,target.copy(label="购买")),null))
    }
    @Test fun imageRequiresStrongEvidence() {
        val d=info.copy(step=Step("检查",Kind.WAIT_IMAGE,image="check.png"))
        val icon=target.copy(label="")
        assertEquals(icon,d.chooseAnchor(game,emptyList(),icon))
        assertNull(d.chooseAnchor(game,emptyList(),icon.copy(confidence=.85f)))
        assertNull(d.chooseAnchor(game,emptyList(),icon.copy(box=Region(-1,12,180,65))))
    }
    private fun fixture(block:(Store,TaskRecord,Repair)->Unit) {
        val store=Store(dir.newFolder())
        store.save(old)
        val bytes=byteArrayOf(1,2,3)
        store.failure(old,1,"打开任务 · 等待目标超时",bytes)
        block(store,Reports.latest(store,old)!!,Repair(target,bytes,bytes.fingerprint()))
    }
    @Test fun confirmSavesOnlyTargetWithUndo() = fixture { store,record,item ->
        val saved=store.confirmRepair(old,record,info,item)
        assertEquals(step.copy(region=target.box.padded(game),x=550,y=230,allowRetry=false,manual=true),saved.steps.single())
        assertEquals(old,store.restore(saved,store.revisions(saved).single()))
        assertThrows(IllegalArgumentException::class.java) { store.confirmRepair(old,record,info,item) }
    }
    @Test fun rejectStaleImageOrReview() = fixture { store,record,item ->
        assertThrows(IllegalArgumentException::class.java) {store.confirmRepair(old,record.copy(state=TaskState.REVIEW),info,item)}
        store.snapshot(old,record.failureImage,byteArrayOf(9))
        assertThrows(IllegalArgumentException::class.java) {store.confirmRepair(old,record,info,item)}
        assertEquals(old,store.scripts().single())
    }
    @Test fun advisoryAiNeverSeesPosition() {
        val a=info.copy(uniqueCandidate=true)
        assertTrue("uniqueCandidate" in a.payload().toString())
        assertFalse("500" in a.payload().toString())
        assertEquals(Advice.REGION,a.parse("""{"advice":"REGION"}"""))
        assertTrue(runCatching { a.parse("""{"advice":"REGION","x":99}""") }.isFailure)
    }
}
