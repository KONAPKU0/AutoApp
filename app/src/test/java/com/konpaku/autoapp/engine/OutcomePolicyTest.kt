package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.OutcomeWatch.Decision.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class OutcomePolicyTest {
    private val nav = Step("点击任务", Kind.TAP_TEXT, text = "任务")
    private val wait = Step("验证", Kind.WAIT_TEXT, text = "每日任务", image = "task.png",
        region = Region(5, 10, 140, 90), threshold = .91f)

    @Test fun detectStandaloneLoadingHintsAcrossLocales() {
        for (s in listOf(" Now Loading...", "Loding…", "CONNECTING", "読み込み中・・・",
            "通信中", "ロード中", "加載中", "載入中 ５０％", "連線中…", "加载中…")) {
            assertTrue(s, isLoadingLabel(s))
        }
        for (s in listOf("Loading Tips", "Reloading", "Connecting rewards", "加载中心", "通信中断", "")) {
            assertFalse(s, isLoadingLabel(s))
        }
    }

    @Test fun oldScriptsHonorNextExplicitWaitAndBoundaries() {
        val old = Json.decodeFromString<Step>("""{"name":"Open","kind":"TAP_TEXT","text":"Tasks"}""")
        assertTrue(old.verifyResult)
        assertEquals(Outcome(wait.text, wait.image, wait.region, wait.threshold), old.resultMarker(wait))
        assertNull(old.copy(breakAfter = true).resultMarker(wait))
        assertNull(old.resultMarker(wait.copy(text = "Loading…")))
        assertNull(old.resultMarker(nav))
        assertNull(wait.resultMarker(wait))
        val custom = Outcome("自定义结果")
        assertEquals(custom, old.copy(outcome = custom).resultMarker(wait))
    }

    @Test fun onlyExactNavigationTargetsQualify() {
        assertTrue(nav.navigationTarget())
        for (word in listOf("任務", "ミッション", "Tasks", "ＤＡＩＬＹ　ＭＩＳＳＩＯＮＳ")) {
            assertTrue(word, nav.copy(text = word).navigationTarget())
        }
        for (word in listOf("任务|领取", "领取任务", "确认", "任务奖励", "返回", "OK", "受け取る",
                "purchase", "Claim", "Confirm", "Close", "购买", "登录", "")) {
            assertFalse(word, nav.copy(text = word).navigationTarget())
        }
        assertFalse(nav.copy(kind = Kind.TAP).navigationTarget())
        assertFalse(nav.copy(kind = Kind.TAP_IMAGE, text = "", image = "任务.png").navigationTarget())
    }

    @Test fun corruptedOutcomeFailsValidationBeforeAnyTouch() {
        fun validate(step: Step) = checkScript(Script(Game("test.pkg","test"),"test",listOf(step)),1,null)
        val good = nav.copy(outcome = Outcome(text = "每日任务"))
        validate(good)
        for (bad in listOf(Outcome(), Outcome(text = "Loading..."), Outcome(image = "../other.png"),
                Outcome("目标", region = Region(5, 10, 5, 90)), Outcome("目标", threshold = .2f))) {
            assertThrows(IllegalArgumentException::class.java) { validate(nav.copy(outcome = bad)) }
        }
        assertThrows(IllegalArgumentException::class.java) { validate(wait.copy(outcome = good.outcome)) }
    }

    @Test fun slowTransitionNeedsTwoConsecutiveMatchesAndNeverRearmsRetry() {
        val watch = OutcomeWatch(0, true)
        assertEquals(WAIT, watch.inspect(500, true, false))
        assertEquals(WAIT, watch.inspect(3000, false, true))
        assertEquals(WAIT, watch.inspect(4500, false, true))
        assertEquals(WAIT, watch.inspect(6000, true, false))
        assertEquals(VERIFIED, watch.inspect(6300, true, false))
    }

    @Test fun ignoredMenuTapsRespectCooldownAndMaxRetries() {
        val watch = OutcomeWatch(0, true)
        assertEquals(WAIT, watch.inspect(2900, false, true))
        watch.defer(3000)
        assertEquals(WAIT, watch.inspect(3001, false, true))
        assertEquals(WAIT, watch.inspect(5999, false, true))
        assertEquals(RETRY, watch.inspect(6000, false, true))
        watch.retried(6100)
        assertEquals(WAIT, watch.inspect(9000, false, true))
        assertEquals(RETRY, watch.inspect(9100, false, true))
        watch.retried(9300)
        assertEquals(WAIT, watch.inspect(12_000, false, true))
        assertEquals(WAIT, watch.inspect(30_000, false, true))
        assertEquals(2, watch.retries)
    }

    @Test fun pauseContextChangeOrNoPermissionDisableFutureTaps() {
        val watches = listOf(OutcomeWatch(0, false),
            OutcomeWatch(0, true).apply { suspendRetries() },
            OutcomeWatch(0, true).apply { inspect(100, false, false) })
        for (watch in watches) {
            assertEquals(WAIT, watch.inspect(5_000, false, true))
            assertEquals(WAIT, watch.inspect(10_000, false, true))
            assertEquals(WAIT, watch.inspect(15_000, true, false))
            assertEquals(VERIFIED, watch.inspect(16_000, true, false))
        }
    }
}
