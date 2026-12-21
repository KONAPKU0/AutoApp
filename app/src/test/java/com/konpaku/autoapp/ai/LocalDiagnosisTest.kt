package com.konpaku.autoapp.ai

import com.konpaku.autoapp.data.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class LocalDiagnosisTest {
    private val step = Step("入口",Kind.TAP_TEXT,text="任务",timeoutMs=10_000,
        region=Region(0,0,100,80),outcome=Outcome("每日"))
    private val info = Diagnosis(step,true,false,hasFrame=true,target=Finding.MISSING,result=Finding.MISSING)
    private val record = TaskRecord("example","2026-01-01","test.demo","示例","a","流程","b","id",
        "示例",1,TaskState.FAILED,100,100,step=1,reason="入口 · 等待目标超时",failureImage="failure-100.jpg")

    @Test fun onlyCoarsePatternIsSharedOnDemand() {
        fun facts(pattern: FailurePattern? = null): JsonObject {
            val user = info.payload(pattern).jsonObject.getValue("messages").jsonArray.last().jsonObject
            return Json.parseToJsonElement(user.getValue("content").jsonPrimitive.content).jsonObject
        }
        val body=facts(FailurePattern.REPEATED).toString()
        assertEquals("REPEATED",facts(FailurePattern.REPEATED).getValue("localPattern").jsonPrimitive.content)
        assertFalse(body.contains(record.failureImage))
        assertFalse(body.contains(record.reason))
        assertFalse(facts().containsKey("localPattern"))
        assertTrue(runCatching { info.copy(sensitive=true).payload(FailurePattern.REVIEW) }.isFailure)
    }
    @Test fun precedencePreventsRepeatActionsAndEditingProtectedScreens() {
        val pending = LocalDiagnosis(info.copy(pending=true,loading=true),beforeResult=MatchProof(matched=true))
        assertEquals(FailurePattern.UNCERTAIN,pending.pattern)
        assertFalse(pending.permitsEdit(record))
        for (entry in listOf(info.copy(sensitive=true),info.copy(popup=true),info.copy(disconnected=true),
            info.copy(hasFrame=false),info.copy(target=Finding.SIZE),info.copy(result=Finding.PRESENT))) {
            assertFalse(LocalDiagnosis(entry,beforeResult=MatchProof()).permitsEdit(record))
        }
        val loading = LocalDiagnosis(info.copy(loading=true),beforeResult=MatchProof())
        assertTrue(loading.permitsEdit(record))
        assertFalse(loading.permitsEdit(record.copy(state=TaskState.REVIEW)))
        assertFalse(loading.permitsEdit(record.copy(failureImage="failure.jpg")))
        assertFalse(loading.permitsEdit(record.copy(reason="其他 · 等待目标超时")))
        assertFalse(loading.permitsEdit(record.copy(reason="入口 · 等待点击结果超时")))
    }

    @Test fun conflictNeedsDirectEvidenceOnSceneAndCannotBecomeTimeout() {
        val found = MatchProof(score=.97f,minimum=.76f,matched=true)
        val older = LocalDiagnosis(info,beforeResult=found)
        assertEquals(FailurePattern.COLLISION,older.pattern)
        assertFalse(older.permitsEdit(record))
        val incident = record.copy(reason="入口 · 点击前已存在结果标志，无法区分页面")
        assertFalse(LocalDiagnosis(info,found,MatchProof(),found,preconditionFailed=true).permitsEdit(incident))
        assertTrue(LocalDiagnosis(info,found,found,found,preconditionFailed=true).permitsEdit(incident))
        assertFalse(LocalDiagnosis(info,found,found,found.copy(veto=true),preconditionFailed=true).permitsEdit(incident))
    }

    @Test fun repeatedFailuresAreDistinctFromSlowSuccessfulLookups() {
        val verified = Observation(AttemptResult.VERIFIED,8_400)
        val missing = Observation(AttemptResult.TARGET_MISS,10_000)
        val optional = Observation(AttemptResult.OPTIONAL,10_000)
        val slow = LocalDiagnosis(info,observations=listOf(verified,verified,missing,optional))
        assertEquals(FailurePattern.SLOW,slow.pattern)
        assertTrue(slow.lines.any { "8400" in it })
        val latest = LocalDiagnosis(info,observations=listOf(verified,verified,missing,optional,optional,missing,optional))
        assertEquals(FailurePattern.REPEATED,latest.pattern)
        assertEquals(2,latest.recent.targets)
        assertEquals(3,latest.recent.absent)
        assertEquals(0,latest.recent.passed)
        assertFalse(slow.report.payload().toString().contains("8400"))
    }

    @Test fun ambiguousOrVetoedImagesDoNotGenerateEdits() {
        val near = MatchProof(score=.856f,minimum=.90f,image=true)
        assertEquals(FailurePattern.NEAR,LocalDiagnosis(info,near).pattern)
        for (probe in listOf(near.copy(veto=true),near.copy(second=.83f),near.copy(count=2))) {
            val entry = LocalDiagnosis(info,probe,beforeResult=MatchProof())
            assertEquals(FailurePattern.AMBIGUOUS,entry.pattern)
            assertFalse(entry.permitsEdit(record))
        }
    }

    @Test fun retargetDraftKeepsRecordedOffsetAndNeverGrantsRetry() {
        val original = step.copy(textAnchor=Region(10,10,90,50),image="old.png",x=30,y=20)
        val candidate = Repair(Anchor(Region(300,200,380,240),.98f,"任务"),byteArrayOf(),byteArrayOf())
        val revised = original.retargeted(Game("sample.app","示例"),candidate,"preview")
        assertEquals(320,revised.x)
        assertEquals(210,revised.y)
        assertEquals(candidate.anchor.box,revised.templateBox)
        assertNull(revised.textAnchor)
        assertEquals(original.outcome,revised.outcome)
        assertFalse(revised.allowRetry)
    }
}
