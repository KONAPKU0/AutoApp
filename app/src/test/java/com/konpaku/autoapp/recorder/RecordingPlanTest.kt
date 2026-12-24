package com.konpaku.autoapp.recorder

import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.checkScript
import com.konpaku.autoapp.engine.StableObservation
import com.konpaku.autoapp.engine.audit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecordingPlanTest {
    @get:Rule val folder=TemporaryFolder()
    private val game=Game("game.test","测试")
    private val roi=Region(100,100,270,210)
    private fun tap(text:String,status:String,n:Int=0)=Step("点击「$text」",Kind.TAP_TEXT,160,140,
        text=text,image="target-$n.png",before="before-$n.jpg",after="after-$n.jpg",
        delayMs=280,timeoutMs=21_000,region=Region(50,20,310,250),
        outcome=Outcome(status,"outcome-$n.png",roi,.91f))
    private val claim=tap("领取奖励","已领取")
    private fun script(vararg steps:Step)=Script(game,"日常",steps.toList())

    @Test fun recordedClaimCreatesTwoPositiveObservationsWithoutExtraInput() {
        val source=script(claim)
        val plan=source.recordingPlan(null)
        assertEquals(RecordingChange.BRANCH,plan.proposals.single().kind)
        val adjusted=plan.applyTo(source,setOf(0))
        checkScript(adjusted,1,null)
        val guard=adjusted.steps.single()
        assertEquals(Kind.IF,guard.kind)
        assertTrue(guard.stableObservation)
        assertTrue(guard.no.single().stableObservation)
        assertEquals("领取奖励",guard.text)
        assertEquals("已领取",guard.otherwiseText)
        assertEquals(roi,guard.region)
        assertEquals(280L,guard.delayMs)
        assertEquals(claim.copy(delayMs=0,allowRetry=false),guard.yes.single())
        assertEquals(Kind.WAIT_TEXT,guard.no.single().kind)
        assertEquals("已领取",guard.no.single().text)
        assertEquals(roi,guard.no.single().region)
        assertTrue(adjusted.audit { true }.issues.none { "末尾" in it.reason })
        assertTrue(script(guard.copy(no=emptyList())).audit { true }.issues.any { "末尾" in it.reason })
        assertSame(claim,source.steps.single())
        assertTrue(adjusted.recordingPlan(null).proposals.isEmpty())
    }

    @Test fun languagePairsMustBeExplicitAndConsistent() {
        for ((action,result) in listOf("领取" to "已领取","一鍵領取" to "已全部領取",
                "一括受取" to "すべて受取済み","Claim All" to "All claimed","簽到" to "已簽到")) {
            assertTrue(recordedStatus(action,result))
            assertEquals(RecordingChange.BRANCH,
                script(tap(action,result)).recordingPlan(null).proposals.single().kind)
        }
        assertFalse(recordedStatus("Claim","已领取"))
        assertFalse(recordedStatus("Claim All","Already Claimed"))
        assertFalse(recordedStatus("一括受取","受取済み"))
        assertFalse(recordedStatus("一鍵領取","已領取"))
        assertFalse(recordedStatus("领取","获得道具"))
    }

    @Test fun interruptedOrChangingObservationsNeverChooseTheFirstBranch() {
        val gate=StableObservation()
        assertFalse(gate.observe(true))
        assertFalse(gate.observe(null))
        assertFalse(gate.observe(true))
        assertFalse(gate.observe(false))
        assertTrue(gate.observe(false))
        assertThrows(IllegalArgumentException::class.java) {
            checkScript(script(claim.copy(stableObservation=true)),1,null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            checkScript(script(Step("载入",Kind.WAIT_TEXT,text="通信中",stableObservation=true)),1,null)
        }
        checkScript(script(Step("载入",Kind.WAIT_TEXT,text="通信中")),1,null)
    }

    @Test fun unverifiedEditedDisabledOrRemoteMarkersNeverAllowSkipping() {
        val result=requireNotNull(claim.outcome)
        val cases=listOf(
            claim.copy(before=""),
            claim.copy(after=""),
            claim.copy(verifyResult=false),
            claim.copy(enabled=false),
            claim.copy(breakAfter=true),
            claim.copy(outcome=result.copy(region=null)),
            claim.copy(outcome=result.copy(region=Region(500,400,700,600))),
            claim.copy(outcome=result.copy(threshold=.8f)),
            claim.copy(outcome=result.copy(text="无奖励|已领取")),
            claim.copy(outcome=result.copy(text="获得道具")),
            claim.copy(outcome=result.copy(image="")),
            claim.copy(outcome=result.copy(text="Loading")),
            claim.copy(otherwiseText="完成"),
            claim.copy(outcome=null)
        )
        for(step in cases) assertTrue(script(step).recordingPlan(null).proposals.isEmpty())
        assertTrue(script(claim).recordingPlan(null) { it!=claim.before }.proposals.isEmpty())
    }

    @Test fun additionalWaitUsesRawGapWithoutReplacingExistingResultOrGesture() {
        val start=tap("任务","每日任务")
        val next=tap("主页","活动公告",1)
        val input=script(start,next)
        val raw=input.copy(steps=listOf(start,next.copy(delayMs=13_000)))
        val plan=input.recordingPlan(raw)
        assertEquals(RecordingChange.WAIT,plan.proposals.single().kind)
        val revised=plan.applyTo(input,setOf(0))
        assertEquals(3,revised.steps.size)
        assertSame(start,revised.steps.first())
        assertSame(next,revised.steps.last())
        val wait=revised.steps[1]
        assertEquals(Kind.WAIT_TEXT,wait.kind)
        assertEquals(next.region,wait.region)
        assertEquals("主页",wait.text)
        assertEquals(26_000L,wait.timeoutMs)
        assertTrue(revised.recordingPlan(raw).proposals.none { it.kind==RecordingChange.WAIT })
    }

    @Test fun manualPauseAndDifferentRecordingsDoNotBorrowTiming() {
        val start=tap("任务","每日任务")
        val next=tap("主页","活动公告",1)
        val input=script(start,next)
        val raw=input.copy(steps=listOf(start.copy(breakAfter=true),next.copy(delayMs=3000)))
        assertFalse(input.recordingPlan(raw).proposals.any { it.kind==RecordingChange.WAIT })
        assertFalse(input.recordingPlan(raw.copy(id="another",steps=listOf(start,next.copy(delayMs=3000))))
            .proposals.any { it.kind==RecordingChange.WAIT })
        assertFalse(input.copy(steps=listOf(start.copy(outcome=null),next))
            .recordingPlan(raw.copy(steps=listOf(start,next.copy(delayMs=3000)))).proposals.any { it.kind==RecordingChange.WAIT })
    }

    @Test fun onlyIdenticalRecordedNavigationCanBecomeExecutableLoops() {
        val a=tap("任务","每日任务")
        val b=tap("主页","活动公告",1)
        val input=script(a,b,a,b,a,b)
        val plan=input.recordingPlan(null)
        assertEquals(RecordingChange.LOOP,plan.proposals.single().kind)
        val loop=plan.applyTo(input,setOf(0)).steps.single()
        assertEquals(3,loop.count)
        assertEquals(input.steps,List(loop.count){loop.yes}.flatten())
        val approximate=script(a,b,a.copy(delayMs=400),b).recordingPlan(null)
        assertTrue(approximate.findings.any { it.contains("相似导航") })
        assertFalse(approximate.proposals.any { it.kind==RecordingChange.LOOP })
        for (risk in listOf(claim, tap("充值","确定"),tap("确认","完成"),tap("领取","领取成功"))) {
            val mixed=script(a,risk,a,risk).recordingPlan(null)
            assertTrue(mixed.proposals.none { it.kind==RecordingChange.LOOP })
        }
    }

    @Test fun finalWaitIsReadOnlyAndOnlySelectedSuggestionsApply() {
        val back=tap("主页","任务列表",1)
        val source=script(claim,back)
        val plan=source.recordingPlan(null)
        assertEquals(listOf(RecordingChange.BRANCH,RecordingChange.FINISH),plan.proposals.map { it.kind })
        val revised=plan.applyTo(source,setOf(1))
        assertEquals(source.steps,revised.steps.take(2))
        val finish=revised.steps.last()
        assertEquals(Kind.WAIT_TEXT,finish.kind)
        assertEquals(back.outcome?.image,finish.image)
        assertEquals(back.outcome?.text,finish.text)
        assertEquals(500L,finish.delayMs)
        assertFalse(revised.recordingPlan(null).proposals.any { it.kind==RecordingChange.FINISH })
        assertThrows(IllegalArgumentException::class.java) { plan.applyTo(source.copy(name="已变更"),setOf(0)) }
        assertThrows(IllegalArgumentException::class.java) { plan.applyTo(source,setOf(7)) }
        assertThrows(IllegalArgumentException::class.java) { plan.applyTo(source,emptySet()) }
    }

    @Test fun saveAndUndoRestoresOriginalWhileKeepingRawEvidenceAndAssets() {
        val store=Store(folder.newFolder())
        val original=script(claim)
        val raw=original.copy(steps=listOf(claim.copy(kind=Kind.TAP)))
        listOf(claim.before,claim.after,claim.image,requireNotNull(claim.outcome).image).forEach {
            store.snapshot(original,it,byteArrayOf(1,2,3))
        }
        store.saveRaw(raw)
        store.save(original)
        val revised=original.recordingPlan(raw).applyTo(original,setOf(0))
        store.save(revised)
        assertEquals(revised,store.scripts().single())
        val restored=store.restore(revised,store.revisions(revised).first())
        store.save(restored)
        assertEquals(original,store.scripts().single())
        assertEquals(raw,store.raw(original))
        assertArrayEquals(byteArrayOf(1,2,3),store.file(original,claim.before).readBytes())
    }

    @Test fun unresolvedRepeatedRewardAndSensitiveActionsGetExplicitWarnings() {
        val input=script(claim.copy(outcome=null),claim.copy(outcome=null),tap("确认","完成"),tap("充值","支付"))
        val analysis=input.recordingPlan(null)
        assertTrue(analysis.findings.any { it.contains("重复点击") })
        assertTrue(analysis.findings.any { it.contains("确认弹窗") })
        assertTrue(analysis.findings.any { it.contains("受限") })
        assertTrue(analysis.proposals.isEmpty())
    }
}
