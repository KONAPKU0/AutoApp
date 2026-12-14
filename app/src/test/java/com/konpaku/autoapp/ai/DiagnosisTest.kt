package com.konpaku.autoapp.ai

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Test

class DiagnosisTest {
    private val step = Step("自定义失败记录", Kind.TAP_TEXT, text = "任务", timeoutMs = 15_000,
        before = "private-frame.jpg", outcome = Outcome(text = "ミッション"))
    private val script = Script(Game("private.name", "模拟"), "私人脚本", listOf(step))
    private val loading = Diagnosis(step, timeout = true, pending = false, loading = true, target = Finding.MISSING,
        before = listOf("任务", "UID186451", "信箱"), observed = listOf("这是我的昵称", "デイリー"), hasFrame = true)

    @Test fun payloadContainsOnlyExplicitMenuWordsAndDerivedStates() {
        val safe = loading.copy(step = step.copy(text = "敏感自定义文字")).payload().toString()
        for (allowed in listOf("デイリー", "ミッション", "信箱", "MISSING", "WAIT")) assertTrue(allowed, allowed in safe)
        for (privateData in listOf(step.name, "敏感自定义文字", "UID", "186451", "昵称", "jpg", "image_url",
            script.name, script.game.pkg, script.id)) assertFalse(privateData, privateData in safe)
    }

    @Test fun loginPaymentAndLostConnectionDisableRequestsAndChanges() {
        for (item in listOf(
            loading.copy(observed = listOf("请输入密码")), loading.copy(before = listOf("購入しますか")),
            loading.copy(disconnected = true), loading.copy(sensitive = true), loading.copy(popup = true)
        )) {
            assertFalse(item.canSend)
            assertNull(item.proposedTimeout())
            assertThrows(IllegalArgumentException::class.java) { item.payload() }
        }
    }

    @Test fun acceptsOnlyLocallyAllowedEnumsAndRejectsCommandsOrAChangedTimeout() {
        assertEquals(Advice.WAIT, loading.parse("""{"advice":"WAIT"}"""))
        for (text in listOf(
            """{"advice":"WAIT","timeoutMs":1}""", """{"advice":"WAIT","shell":"input tap"}""",
            """{"advice":"DEVICE"}""", """{"advice":"RUN"}""", "not json"
        )) assertThrows(InvalidSuggestion::class.java) { loading.parse(text) }
    }

    @Test fun onlyAllowedEditIsValidatedTimeoutIncreaseForTheSameStep() {
        assertEquals(Advice.WAIT, loading.local)
        assertEquals(script.copy(steps = listOf(step.copy(timeoutMs = 30_000))), loading.applyConfirmedTimeout(script, 0))
        assertEquals(180_000L, loading.copy(step = step.copy(timeoutMs = 125_000)).proposedTimeout())
        assertNull(loading.copy(step = step.copy(timeoutMs = 180_000)).proposedTimeout())
        val changed = script.copy(steps = listOf(step.copy(name = "replacement")))
        assertThrows(IllegalArgumentException::class.java) { loading.applyConfirmedTimeout(changed, 0) }
        assertThrows(IllegalArgumentException::class.java) { loading.applyConfirmedTimeout(script, 1) }
    }

    @Test fun uncertainClaimsNeverGenerateTimeoutChangesOrAutomaticRetry() {
        val pending = loading.copy(step = step.copy(text = "领取奖励"), pending = true, result = Finding.PRESENT)
        assertEquals(Advice.RESULT, pending.local)
        assertNull(pending.proposedTimeout())
        assertFalse(pending.canReRecord)
        assertThrows(InvalidSuggestion::class.java) { pending.parse("""{"advice":"WAIT"}""") }
        assertEquals(Advice.CHECKPOINT, pending.parse("""{"advice":"CHECKPOINT"}"""))
    }

    @Test fun changedLayoutAndLostContextPreferLocalVisualEvidence() {
        val moved = loading.copy(loading = false, target = Finding.MOVED)
        assertEquals(Advice.REGION, moved.local)
        assertTrue(moved.canReRecord)
        assertFalse(moved.copy(step = step.copy(kind = Kind.WAIT_TEXT)).canReRecord)
        assertFalse(moved.copy(step = step.copy(enabled = false)).canReRecord)
        assertNull(moved.proposedTimeout())
        assertEquals(Advice.BEFORE, moved.copy(target = Finding.MISSING).local)
        assertEquals(Advice.SIZE, moved.copy(target = Finding.SIZE).local)
        assertEquals(Advice.REVIEW, moved.copy(step = null).local)
        assertFalse(moved.copy(hasFrame = false).canSend)
    }
}
