package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Test

class LiveNoticeTest {
    private val game = Game("example.popup","Test")
    private val tap = Step("点击",Kind.TAP,920,155,before="open.jpg")
    private val raw = Script(game,"Demo",listOf(tap))

    @Test fun onlyASingleUninterruptedRecordedTapCanBeTaught() {
        assertEquals(tap,raw.noticeTap(game))
        for (steps in listOf(emptyList(),listOf(tap,tap),listOf(tap.copy(kind=Kind.SWIPE)),
            listOf(tap.copy(kind=Kind.LONG_PRESS)),listOf(tap.copy(before="")),
            listOf(tap.copy(breakAfter=true)),listOf(tap.copy(x=2)))) {
            assertTrue(runCatching { raw.copy(steps=steps).noticeTap(game) }.isFailure)
        }
        assertTrue(runCatching { raw.noticeTap(game.copy(dpi=200)) }.isFailure)
    }

    @Test fun brightOrDarkCrossIsDistinctFromAPlusAndAFlatPanel() {
        fun icon(offset: Int, xShape: Boolean) = IntArray(46 * 38) {
            val x = kotlin.math.abs(it%46-23-offset)
            val y = kotlin.math.abs(it/46-19)
            val marked = if (xShape) kotlin.math.abs(x-y)<=1 else x<=1 || y<=1
            if (marked) 0xffffff else 0x252525
        }
        assertTrue(closeCross(icon(0,true),46,38))
        val offset = icon(4,true)
        assertTrue(closeCross(IntArray(offset.size) { offset[it] xor 0xffffff },46,38))
        assertFalse(closeCross(icon(0,false),46,38))
        assertFalse(closeCross(IntArray(46*38),46,38))
        assertFalse(closeCross(IntArray(10),46,38))
    }

    @Test fun aChoiceOrNetworkErrorIsNeverASimpleNotice() {
        val rule = PopupRule("活动公告","response",stepsDigest="a".repeat(64),learnedFrom=raw.id)
        val header = "活动公告" to .99f
        assertEquals(rule,selectPopup(listOf(rule),listOf(header,"关闭" to .98f)))
        for (option in listOf("请选择角色","選擇伺服器","選択してください","Choose","Yes","是否继续",
            "取消","Agree","通信エラー","重试","付费","验证码","受取","登录")) {
            assertTrue(option,runCatching { selectPopup(listOf(rule),listOf(header,option to .91f)) }.isFailure)
        }
        assertNull(selectPopup(listOf(rule),listOf("陌生窗口" to .99f)))
        assertFalse(passiveNotice(listOf("公告","请选","择奖励")))
    }

    @Test fun reuseIncludesThePausedRouteButNeverTheHelperOrDisabledRules() {
        val rule = PopupRule("公告","helper",stepsDigest="a".repeat(64),learnedFrom=raw.id)
        val profile = GameAssist(popups=listOf(rule))
        profile.validate()
        assertTrue(profile.forRoute("helper").popups.isEmpty())
        for (route in listOf("paused","another")) {
            assertEquals(rule,selectPopup(profile.forRoute(route).popups,listOf("公告" to .99f)))
        }
        assertNull(selectPopup(listOf(rule.copy(enabled=false)),listOf("公告" to .99f)))
        assertNull(selectPopup(emptyList(),listOf("公告" to .99f)))
        val budget = PopupBudget()
        assertEquals(1,budget.take(rule,false))
        assertTrue(runCatching { budget.take(rule,false) }.isFailure)
    }
}
