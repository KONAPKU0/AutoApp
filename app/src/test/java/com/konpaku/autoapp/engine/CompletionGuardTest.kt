package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class CompletionGuardTest {
    private val page = listOf(StatusWord("Daily tasks",170,65),StatusWord("Training",290,350))
    private fun words(text:String) = page+StatusWord(text,820,350)
    private fun tap(label:String) = Step(label,Kind.TAP_TEXT,820,350,text=label,before="before.jpg")
    private fun script(label:String) = Script(Game("com.example.demo","Demo"),"Test",
        listOf(tap(label),Step("奖励",Kind.WAIT_TEXT,text="奖励"),Step("返回",Kind.TAP_TEXT,text="返回")))
    private fun guard(label:String,done:String,n:Int=1):Step {
        val source=script(label)
        val proposal=source.steps.first().suggestCompletion(words(label),words(done))
        return source.withCompletion(0,n,proposal).steps.first()
    }

    @Test fun serializedEvidenceSelectsOnlyTheConfirmedRangeAndWaitsOnUnfamiliarScreens() {
        val source=script("一鍵領取")
        val proof=source.steps.first().suggestCompletion(words("一鍵領取"),words("暫無可領取獎勵"))
        val edit=source.withCompletion(0,2,proof)
        val saved=Json.decodeFromString<Script>(Json.encodeToString(edit))
        assertEquals(source.steps.last(),saved.steps.last())
        val gate=saved.steps.first()
        assertTrue(gate.stableObservation)
        assertEquals(TimeoutAction.PAUSE,gate.onTimeout)
        assertEquals(source.steps.take(2),gate.yes)
        assertEquals(true,gate.observeCompletion(words("一鍵領取")))
        assertEquals(false,gate.observeCompletion(words("暫無可領取獎勵")))
        assertNull(gate.observeCompletion(words("已領取")))
        assertNull(gate.observeCompletion(words("暫無可領取獎勵").drop(1)))
        assertNull(gate.observeCompletion(words("暫無可領取獎勵")+StatusWord("領取",50,100)))
        assertNull(gate.observeCompletion(words("暫無可領取獎勵")+StatusWord("通信中",50,100)))
        assertNull(gate.observeCompletion(words("暫無可領取獎勵")+page.first()))
        assertNull(gate.observeCompletion(page+StatusWord("暫無可領取獎勵",820,350,.3f)))
        assertNull(gate.observeCompletion(page+StatusWord("暫無可領取獎勵",820,390)))
        assertEquals(source.steps,saved.insertSteps(0,1,gate.yes).steps)
    }

    @Test fun singularEvidenceNeverGrantsATaskWideSkip() {
        for ((button,status) in listOf("一键领取" to "已领取","Claim All" to "Claimed",
            "一括受取" to "受取済み","一键派遣" to "已经派遣")) {
            assertThrows(IllegalArgumentException::class.java) { guard(button,status) }
        }
        assertThrows(IllegalArgumentException::class.java) { guard("派遣","已派遣",2) }
        val gate=guard("派遣","已经派遣")
        assertNull(gate.observeCompletion(page+StatusWord("已经派遣",820,470)))
        assertEquals(false,gate.observeCompletion(words("已经派遣")+StatusWord("派遣",820,470)))
        assertNull(gate.observeCompletion(words("已经派遣")+StatusWord("派遣",820,350)))
        assertEquals(false,guard("一括受取","全て受取済み",2).observeCompletion(words("全て受取済み")))
    }

    @Test fun stableFramesAndValidatedStructureAreRequiredEvenForImportedScripts() {
        val gate=guard("Claim all","All claimed")
        val stable=StableObservation()
        fun seen(text:String) = stable.observe(gate.observeCompletion(words(text)))
        assertFalse(seen("All claimed"))
        assertFalse(seen("Loading"))
        assertFalse(seen("All claimed"))
        assertTrue(seen("All claimed"))
        val source=script("Claim all")
        listOf(gate.copy(onTimeout=TimeoutAction.SKIP_STEP),gate.copy(stableObservation=false),
            gate.copy(otherwiseText="Claimed"),gate.copy(no=gate.yes),
            gate.copy(completionGuard=gate.completionGuard!!.copy(anchors=emptyList()))).forEach {
            assertThrows(IllegalArgumentException::class.java) { checkScript(source.copy(steps=listOf(it)),1,null) }
        }
    }

    @Test fun wrappingPreservesTheOriginalWaitAndCannotHideAnotherTask() {
        val source=script("领取")
        val proof=source.steps.first().suggestCompletion(words("领取"),words("已领取"))
        val wrapped=source.withCompletion(0,1,proof)
        assertEquals("奖励",wrapped.steps.first().yes.single().outcome?.text)
        val mixed=source.copy(steps=listOf(tap("领取"),tap("派遣")))
        val all=mixed.steps.first().suggestCompletion(words("领取"),words("已全部领取"))
        assertThrows(IllegalArgumentException::class.java) { mixed.withCompletion(0,2,all) }
        val variants=source.copy(steps=listOf(tap("领取"),tap("派遣|开始派遣")))
        assertThrows(IllegalArgumentException::class.java) { variants.withCompletion(0,2,all) }
    }

    @Test fun embellishedButtonsAndUnsafeScreensCannotGrantOrSkipAnAction() {
        val group=guard("一键领取","已全部领取")
        for (conflict in listOf("领取×3","一键领取(2)","Claim x4","Claim all!","Pay","购买","网络异常","确认","Loading")) {
            assertNull(conflict,group.observeCompletion(words("已全部领取")+StatusWord(conflict,400,205)))
            assertNull(conflict,group.observeCompletion(words("一键领取")+StatusWord(conflict,400,205)))
        }
        val row=guard("领取","已领取")
        assertNull(row.observeCompletion(words("已领取")+StatusWord("领取1",940,350)))
        assertEquals(false,row.observeCompletion(words("已领取")+StatusWord("领取1",940,500)))
    }

    @Test fun aButtonCaptionCannotServeAsItsOwnRowLandmark() {
        val near=listOf(StatusWord("Daily",200,60),StatusWord("Free",815,345))
        assertThrows(IllegalArgumentException::class.java) {
            tap("领取").suggestCompletion(near+StatusWord("领取",820,350),near+StatusWord("已领取",820,350))
        }
    }

    @Test fun reflowAndUnrelatedSidePanelAreNotCompletionEvidence() {
        val single=guard("领取","已领取")
        val left=StatusWord("无可领取报酬",80,120)
        assertEquals(true,single.observeCompletion(words("领取")+left))
        val moved=words("前往")+StatusWord("领取全部",80,120)
        assertNull(single.observeCompletion(moved))
        assertNull(single.observeCompletion(moved+StatusWord("已领取",820,470)))
        assertThrows(IllegalArgumentException::class.java) {
            tap("领取").suggestCompletion(words("领取")+left,moved)
        }
    }
}
