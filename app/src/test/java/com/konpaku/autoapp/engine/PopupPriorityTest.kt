package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.PopupKind
import com.konpaku.autoapp.data.PopupRule
import org.junit.Assert.*
import org.junit.Test

class PopupPriorityTest {
    private val reward = PopupRule("获得道具","dismiss",kind = PopupKind.REWARD)

    @Test fun confirmationWinsEvenWhenBackgroundOrAlternateMarkerMatches() {
        for (kind in listOf(Kind.WAIT_TEXT, Kind.WAIT_IMAGE, Kind.IF)) {
            for (button in listOf("确定","確認","はい","OK")) {
                val screen = listOf("主页", "已领取", button)
                assertThrows(IllegalStateException::class.java) {
                    kind.guardObservation { screen.any(Safety::approval) }
                    fail("A matching background must not complete $kind")
                }
            }
            kind.guardObservation { listOf("主页","已领取").any(Safety::approval) }
        }
        // Taps use FrameMatcher's independent before-frame and dialog body check.
        Kind.TAP_TEXT.guardObservation { error("Tap validation must remain separate") }
    }

    @Test fun rewardCanBeVerifiedTwiceThenObservedAndClosedByRecordedAction() {
        val watch = OutcomeWatch(0,false)
        val budget = PopupBudget()
        val screen = listOf("获得道具" to .97f, "关闭" to .95f)
        val rule = requireNotNull(selectPopup(listOf(reward),screen))
        val decisions = listOf(500L,1000L).map { time ->
            val arrived = screen.any { matchesText(it.first,"获得道具") }
            if (!rule.belongsToScript(false,{ arrived })) budget.take(rule,true)
            watch.inspect(time,arrived,false)
        }
        assertEquals(listOf(OutcomeWatch.Decision.WAIT,OutcomeWatch.Decision.VERIFIED),decisions)
        assertTrue(rule.belongsToScript(false,{ true }))
        assertTrue(rule.belongsToScript(true,{ error("No tap on a background match") },{ true }))
        assertFalse(rule.belongsToScript(false,{ false }))
        // An unrelated later overlay still has its single approved dismissal available.
        assertEquals(1,budget.take(rule,false))
    }

    @Test fun matchingBackgroundTargetAloneCannotAuthorizeTouchBehindReward() {
        assertFalse(reward.belongsToScript(true,{ true },{ false }))
        assertFalse(reward.belongsToScript(true,{ true }))
    }

    @Test fun warningAndNetworkHandlingStayAheadOfScriptEvidence() {
        for (warning in listOf("確認","确认购买","通信エラー")) {
            assertThrows(IllegalStateException::class.java) {
                selectPopup(listOf(reward),listOf("获得道具" to .99f,warning to .99f))
            }
        }
        for (kind in listOf(PopupKind.NETWORK,PopupKind.MANUAL,PopupKind.NOTICE,PopupKind.EVENT)) {
            val other = reward.copy(kind=kind)
            assertFalse(other.belongsToScript(false,{ error("Not a reward") }))
            assertFalse(other.belongsToScript(true,{ true },{ true }))
        }
    }
}
