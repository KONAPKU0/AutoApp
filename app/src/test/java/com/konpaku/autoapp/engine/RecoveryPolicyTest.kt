package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class RecoveryPolicyTest {
    private val game = Game("example.recovery", "测试")
    private val tap = Step("返回主页", Kind.TAP_TEXT, text = "主页", before = "before-0.jpg",
        region = Region(10, 10, 200, 120))
    private val script = Script(game, "归位", listOf(tap))

    @Test fun defaultsAndBoundedRecovery() {
        val legacy = Json.decodeFromString<Script>("""{"game":{"pkg":"example","name":"测试"},"name":"脚本","steps":[]}""")
        assertEquals(FailureMode.PAUSE, legacy.recovery.mode)
        for (limit in listOf(0, 4, 99)) {
            assertThrows(IllegalArgumentException::class.java) {
                checkScript(script.copy(recovery = Recovery(FailureMode.RESTART, limit)), 1, null)
            }
        }
        for (mode in FailureMode.values()) checkScript(script.copy(recovery = Recovery(mode, 3)), 1, null)
    }

    @Test fun homeRequiresAtLeastTwoAndTwoThirdsOfAnchors() {
        assertFalse(homeVotes(1, 1))
        for ((index, required) in listOf(2, 2, 3, 4, 4).withIndex()) {
            val total = index + 2
            assertFalse(homeVotes(total, required - 1))
            assertTrue(homeVotes(total, required))
        }
        assertFalse(homeVotes(7, 7))
    }

    @Test fun ambiguousPopupConfigurationAndMissingHomeAreRejected() {
        val rule = PopupRule("活动公告", script.id)
        GameAssist(popups = listOf(rule)).validate()
        listOf(
            GameAssist(betweenParts = true),
            GameAssist(anchors = List(7) { Outcome(text = "任务") }),
            GameAssist(popups = listOf(rule, rule.copy(title = " 活动公告 "))),
            GameAssist(popups = listOf(rule.copy(title = "邮件|公告"))),
            GameAssist(popups = listOf(rule.copy(scriptId = "")))
        ).forEach { config -> assertThrows(IllegalArgumentException::class.java) { config.validate() } }
    }

    @Test fun helperMustBeShortRecognizableAndNonSensitive() {
        assertTrue(script.canAssist())
        listOf(tap.copy(before = ""), tap.copy(region = null), tap.copy(kind = Kind.TAP),
            tap.copy(text = "购买"), tap.copy(text = "确认"), tap.copy(kind = Kind.WAIT_TEXT)).forEach {
            assertFalse(script.copy(steps = listOf(it)).canAssist())
        }
        assertFalse(script.copy(steps = List(13) { tap }).canAssist())
    }

    @Test fun storedHomeIsBoundToPackageAndDisplaySettings() {
        val key = profileAssets(game).id
        assertEquals(key, profileAssets(game.copy(name = "改名")).id)
        for (other in listOf(game.copy(pkg = "other"), game.copy(width = 1920),
            game.copy(height = 1080), game.copy(dpi = 320))) assertNotEquals(key, profileAssets(other).id)
    }
}
