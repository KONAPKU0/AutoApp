package com.konpaku.autoapp.ai

import com.konpaku.autoapp.data.Enhancement
import com.konpaku.autoapp.data.Game
import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Outcome
import com.konpaku.autoapp.data.Region
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step
import com.konpaku.autoapp.recorder.CapturedFrame
import com.konpaku.autoapp.recorder.compatibleSamples
import com.konpaku.autoapp.recorder.recordingPlan
import org.junit.Assert.*
import org.junit.Test

class PostAssistTest {
    private val button = PostButton(0,"遠征隊",15_000,true,true,listOf("集結中"),"cropUri","wholeUri")
    private val on = AssistOptions(cloud=true)
    private val original = Step("点击按钮",Kind.TAP_TEXT,text=button.label,image="example.png")
    private fun sample(step: Step = original) = Script(Game("test.local","测试"),"流程",listOf(step))
    private val reply = """{"suggestions":[{"id":0,"name":"打开菜单","mode":"image","timeoutMs":30000,
        "vetoRetry":true,"translation":"远征队","resultIndex":1,"resultTranslation":"集结中"}]}"""

    @Test fun postAnalysisRequiresAnExplicitOptInAndUsefulInputs() {
        for (options in listOf(
            AssistOptions(), on.copy(words=false,crops=false),
            on.copy(words=false,titles=false,translation=false,matching=false),
            on.copy(titles=false,translation=false,matching=false,results=false)
        )) {
            assertFalse(options.allowPost)
            assertThrows(IllegalArgumentException::class.java) { postPayload(listOf(button),options) }
        }
        assertTrue(AssistOptions().realtime)
        assertFalse(on.copy(words=false).allowDiagnosis)
        assertFalse(on.copy(diagnose=false).allowDiagnosis)
    }

    @Test fun localCropAndFullFramePermissionsAreIndependent() {
        val local = postPayload(listOf(button),on).toString()
        assertTrue("cropUri" in local && "wholeUri" !in local)
        val image = postPayload(listOf(button),on.copy(words=false,full=true,crops=false)).toString()
        assertTrue("wholeUri" in image && "cropUri" !in image)
        assertTrue(button.label !in image && button.results.single() !in image)
    }

    @Test fun textFallbackStripsBothImageTypesAndHonorsOutcomePermissions() {
        val text = postPayload(listOf(button),on.copy(crops=false,results=false)).toString()
        assertTrue("image_url" !in text && "cropUri" !in text && "wholeUri" !in text)
        assertTrue(button.label in text && button.results.single() !in text)
        assertFalse(button.copy(label="").usable(on.copy(crops=false,results=false)))
    }

    @Test fun gameLabelsAreNotRestrictedToTheDiagnosisDictionary() {
        for (word in listOf("出撃準備", "遠征隊", "Library 5", "英雄图鉴")) {
            assertEquals("", Suggestions.label(word))
            assertEquals(word, Suggestions.gameLabel(" $word "))
        }
        for (word in listOf("登录奖励","登入獎勵","ログインボーナス","Login Rewards"))
            assertEquals(word,Suggestions.gameLabel(word))
        for (word in listOf("登录验证","付款","購入","Sign in","A|B","密码","a\nb"))
            assertEquals("",Suggestions.gameLabel(word))
    }

    @Test fun manualAndDisabledStepsAreImmutable() {
        for (step in listOf(original.copy(manual=true),original.copy(enabled=false))) {
            val model = sample(step)
            val revised = Suggestions.apply(model,setOf(0),reply,on) { _,_ -> fail("unexpected advice") }
            assertEquals(model,revised)
        }
    }

    @Test fun onlyVerifiedLocalOutcomeNamesCanBeRecommended() {
        val notes = mutableListOf<String>()
        val chosen = Suggestions.apply(sample(),setOf(0),reply,on,mapOf(0 to button.results)) { i, note ->
            assertEquals(0,i)
            notes += note
        }.steps.single()
        assertEquals(original.copy(name="打开菜单",kind=Kind.TAP_IMAGE,timeoutMs=30_000,allowRetry=false),chosen)
        assertNull(chosen.outcome)
        assertTrue(listOf("远征队","集結中","集结中").all { it in notes.single() })
        assertThrows(IllegalStateException::class.java) {
            Suggestions.apply(sample(),setOf(0),reply,on,mapOf(0 to emptyList()))
        }
    }

    @Test fun translationOnlyNeverChangesTargetsNamesRetriesOrTimings() {
        val model = sample()
        val translated = mutableListOf<String>()
        val response = """{"suggestions":[{"id":0,"translation":"远征队","vetoRetry":true}]}"""
        val revised = Suggestions.apply(model,setOf(0),response,
            on.copy(titles=false,matching=false,results=false)) { _,note -> translated += note }
        assertEquals(model,revised)
        assertTrue("远征队" in translated.single() && "集结中" !in translated.single())
    }

    @Test fun manualResultGuardsSurviveLocalAdvice() {
        val near = Region(12,12,90,90)
        val step = original.copy(x=45,y=45,region=near,before="before.jpg",after="after.jpg",text="领取",
            outcome=Outcome("已领取","done.png",near,.92f))
        assertTrue(sample(step).recordingPlan(null).proposals.isNotEmpty())
        assertTrue(sample(step.copy(manual=true)).recordingPlan(null).proposals.isEmpty())
    }

    @Test fun suggestedWaitsRetainDistinctSourceAndDestinationFilters() {
        val near = Region(12,12,90,90)
        val first = original.copy(x=45,y=45,region=near,before="before-0.jpg",after="after-0.jpg",text="任务",
            outcome=Outcome("每日任务","result-a.png",near,.92f))
        val second = first.copy(before="before-1.jpg",after="after-1.jpg",text="主页",
            enhance=Enhancement(scale=2),outcome=Outcome("活动公告","result-b.png",near,.92f,
                enhance=Enhancement(gray=true)))
        val model = sample().copy(steps=listOf(first,second))
        val raw = model.copy(steps=listOf(first,second.copy(delayMs=12_000)))
        val pre = model.recordingPlan(raw).proposals.single().replacement.first()
        assertEquals(Kind.WAIT_TEXT,pre.kind)
        assertEquals(second.enhance,pre.enhance)
        val post = model.recordingPlan(null).proposals.single().replacement.last()
        assertEquals(Kind.WAIT_TEXT,post.kind)
        assertEquals(second.outcome!!.enhance,post.enhance)
    }

    @Test fun conditionalSkipNeverLosesDestinationPreprocessing() {
        val near = Region(12,12,90,90)
        val step = original.copy(x=45,y=45,region=near,before="before.jpg",after="after.jpg",text="领取",
            outcome=Outcome("已领取","done.png",near,.92f,enhance=Enhancement(gray=true)))
        assertTrue(sample(step).recordingPlan(null).proposals.isEmpty())
    }

    @Test fun compactTextIsOnlyAnOptionalButtonSubstring() {
        assertEquals("代行",compactLabel("代行40"))
        assertEquals("遠征隊",compactLabel("遠征隊（１２）"))
        assertNull(compactLabel("第3章"))
        assertNull(compactLabel("已领取50"))
        assertNull(compactLabel("購入20"))
        assertNull(compactLabel("05:30"))
    }

    @Test fun liveMaskSuggestionsRequireCloselySpacedSamplesOfTheSameScreen() {
        val early = CapturedFrame(200,ByteArray(0),IntArray(20))
        fun other(time: Long,n: Int) = CapturedFrame(time,ByteArray(0),IntArray(20) {
            if (it<n) 0xffffff else 0
        })
        assertTrue(compatibleSamples(early,other(400,1)))
        assertFalse(compatibleSamples(early,other(400,10)))
        assertFalse(compatibleSamples(early,other(210,1)))
        assertFalse(compatibleSamples(early,other(1900,1)))
    }
}
