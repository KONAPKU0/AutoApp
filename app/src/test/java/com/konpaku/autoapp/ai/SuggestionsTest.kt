package com.konpaku.autoapp.ai

import com.konpaku.autoapp.data.Game
import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Outcome
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step
import org.junit.Assert.*
import org.junit.Test

class SuggestionsTest {
    private val text = Step("领取", Kind.TAP_TEXT, 230, 650, text = "領取獎勵", image = "button.png")
    private val icon = Step("主页", Kind.TAP_IMAGE, 30, 45, image = "home.png")
    private val script = Script(Game("fake.test", "测试"), "日常", listOf(text, icon, Step("停", Kind.STOP)))

    private fun apply(json: String) =
        Suggestions.apply(script, setOf(0, 1), """{"suggestions":[$json]}""")

    private fun rejects(json: String) {
        assertThrows(Exception::class.java) { apply(json) }
    }

    @Test fun recommendationsPreserveGestureDataAndStepOrder() {
        val result = apply("""
            {"id":1,"name":"返回主页","mode":"keep"},
            {"id":0,"name":"领取奖励","mode":"image","timeoutMs":45000}
        """)
        assertEquals(script.copy(steps = listOf(
            text.copy(name = "领取奖励", kind = Kind.TAP_IMAGE, timeoutMs = 45000),
            icon.copy(name = "返回主页"), script.steps[2]
        )), result)
    }

    @Test fun timeoutDoesNotShrink() {
        val result = apply("""{"id":0,"name":"领取奖励","mode":"text","timeoutMs":5000}""")
        assertEquals(text.timeoutMs, result.steps[0].timeoutMs)
    }

    @Test fun adviceCanVetoButNeverAuthorizeAnotherAttempt() {
        val original = text.copy(outcome = Outcome(text = "已领取", image = "result.png"))
        val disabled = icon.copy(allowRetry = false, verifyResult = false)
        val local = script.copy(steps = listOf(original, disabled))
        val result = Suggestions.apply(local, setOf(0, 1), """{"suggestions":[
            {"id":0,"name":"领取奖励","vetoRetry":true},
            {"id":1,"name":"主页","vetoRetry":false}
        ]}""")
        assertEquals(original.copy(name = "领取奖励", allowRetry = false), result.steps[0])
        assertEquals(disabled, result.steps[1])
        assertEquals(text.copy(outcome = original.outcome), local.steps[0])
    }

    @Test fun rejectsRemoteChangesToOutcomeAndRetryPolicy() {
        rejects("""{"id":0,"name":"领取","verifyResult":false}""")
        rejects("""{"id":0,"name":"领取","outcome":{"text":"奖励"}}""")
        rejects("""{"id":0,"name":"领取","allowRetry":true}""")
        rejects("""{"id":0,"name":"领取","retryCount":2}""")
        rejects("""{"id":0,"name":"领取","vetoRetry":12}""")
    }

    @Test fun companionLabelsAreAllowlistedAndStopAtRecordingBoundaries() {
        val first = icon.copy(outcome = Outcome(text = "ミッション", image = "private.png"))
        val next = text.copy(name = "自定义步骤", delayMs = 250, before = "before.jpg")
        fun context(a: Step, b: Step) = Suggestions.context(script.copy(steps = listOf(a, b)), 0)
        assertEquals(" expectedLabel=ミッション nextLabel=領取獎勵", context(first, next))
        assertEquals(" expectedLabel=ミッション", context(first.copy(breakAfter = true), next))
        assertEquals(" expectedLabel=ミッション", context(first, next.copy(delayMs = 0)))
        assertEquals(" expectedLabel=ミッション", context(first, next.copy(before = "")))
        assertEquals("", context(first.copy(verifyResult = false), next))
        assertEquals("", context(first.copy(outcome = Outcome(text = "任务|UID")), next.copy(text = "任务 1234")))
        assertEquals("", Suggestions.context(script, script.steps.lastIndex))
    }

    @Test fun noCommandsOrUnseenTargets() {
        rejects("""{"id":0,"name":"主页","x":4}""")
        rejects("""{"id":1,"name":"主页","mode":"text"}""")
        rejects("""{"id":1,"name":"主页","mode":"click"}""")
        rejects("""{"id":2,"name":"结束","mode":"image"}""")
        rejects("""{"id":0,"name":"购买"}""")
        rejects("""{"id":0,"name":"点击UID1234"}""")
        rejects("""{"id":0,"name":"这是超过上限十六个字的无效建议名称"}""")
        rejects("""{"id":0,"name":"主页","timeoutMs":99999999}""")
        rejects("""{"id":0,"name":"主页"},{"id":0,"name":"奖励"}""")
        rejects("""{"id":1,"name":"主页","shell":"am start"}""")
        rejects("")
    }

    @Test fun onlyRecognizedButtonLabelsAreShared() {
        for (text in listOf("ID 1234","uid:555555","昵称","abc@example.com","ABC123","每日任務 UID","開始|付款")) {
            assertEquals("", Suggestions.label(text))
        }
        for (text in listOf("每日任務","任务","一括受取","CLAIM ALL","每日任务","活动奖励","イベント","Event Rewards","任務")) {
            assertTrue(Suggestions.label(text).isNotEmpty())
        }
    }

    @Test fun privateScreenStaysLocal() {
        for (word in listOf("購買確認付款", "登入", "验证码", "Enter your password", "ログイン", "パスワード")) {
            assertTrue(Suggestions.privateScreen(listOf("任務", word)))
        }
        assertFalse(Suggestions.privateScreen(listOf("任務", "一鍵領取")))
    }
}
