package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class PopupPolicyTest {
    private val notice = PopupRule("游戏公告","close")
    private val manual = PopupRule("选择服务器","",kind=PopupKind.MANUAL)
    private val network = PopupRule("通信エラー","network",kind=PopupKind.NETWORK,limit=3)
    private val step = Step("关闭", Kind.TAP_TEXT, text = "关闭",before = "before.jpg",region = Region(0,0,50,50))
    private val helper = Script(Game("demo","示例"),"关闭提示",listOf(step),id="close")
    private fun select(vararg words:String) = selectPopup(listOf(notice,manual,network),words.map { it to .99f })

    @Test fun originalNoticeAndManualRulesRoundTrip() {
        val legacy = Json.decodeFromString<PopupRule>("""{"title":"游戏公告","scriptId":"close"}""")
        assertEquals(notice,legacy)
        legacy.requireHelper(helper)
        GameAssist(popups = listOf(legacy,manual,network)).validate()
        assertThrows(IllegalArgumentException::class.java) {
            GameAssist(popups = listOf(manual.copy(scriptId="close"))).validate()
        }
    }

    @Test fun invalidLimitsAndEquivalentTitlesAreRejected() {
        listOf(notice.copy(limit=2), network.copy(limit=0),network.copy(limit=4)).forEach {
            assertThrows(IllegalArgumentException::class.java) { GameAssist(popups=listOf(it)).validate() }
        }
        assertThrows(IllegalArgumentException::class.java) {
            GameAssist(popups=listOf(notice,notice.copy(title="游戏 公告"))).validate()
        }
    }

    @Test fun exactUnambiguousTitlesOnly() {
        assertEquals(notice, select("游戏 公告","关闭"))
        assertEquals(network, select("通信エラー","再接続"))
        assertNull(select("游戏公告已更新"))
        assertNull(selectPopup(listOf(notice.copy(enabled=false)),listOf("游戏公告" to 1f)))
        assertThrows(IllegalStateException::class.java) {
            selectPopup(listOf(notice),listOf("游戏公告" to .81f))
        }
        assertThrows(IllegalStateException::class.java) { select("游戏公告","游戏公告") }
        assertThrows(IllegalStateException::class.java) { select("游戏公告","通信エラー") }
        assertThrows(IllegalStateException::class.java) { select("选择服务器") }
    }

    @Test fun exactMatchDoesNotOverrideSensitiveScreensOrMissingNetworkRules() {
        listOf("重新登录","認証コード","是否购买","確認","服务器维护","立即更新").forEach { warning ->
            assertThrows(IllegalStateException::class.java) { select("游戏公告",warning) }
        }
        listOf("网络异常","連線逾時","ネットワークエラー","Connection lost").forEach {
            assertThrows(IllegalStateException::class.java) { select(it,"Retry") }
        }
    }

    @Test fun reconnectHelperMustBeOneScopedRetryButton() {
        val reconnect = helper.copy(id="network",steps=listOf(step.copy(name="重连",text="再接続")))
        assertTrue(reconnect.supportsPopup(PopupKind.NETWORK))
        assertFalse(reconnect.supportsPopup(PopupKind.NOTICE))
        assertFalse(helper.supportsPopup(PopupKind.NETWORK))
        val tap = reconnect.steps.single()
        listOf(tap.copy(text="重试|关闭"),tap.copy(kind=Kind.TAP_IMAGE),tap.copy(text="领取"),
            tap.copy(text="确认"),tap.copy(before=""),tap.copy(region=null)).forEach {
            assertFalse(reconnect.copy(steps=listOf(it)).supportsPopup(PopupKind.NETWORK))
        }
        assertFalse(reconnect.copy(steps=listOf(tap,tap)).supportsPopup(PopupKind.NETWORK))
    }

    @Test fun helperChangesInvalidateTheConfirmation() {
        val binding = notice.copy(stepsDigest=helper.popupDigest())
        binding.requireHelper(helper.copy(name="改名"))
        assertThrows(IllegalStateException::class.java) { binding.requireHelper(null) }
        assertThrows(IllegalStateException::class.java) {
            binding.requireHelper(helper.copy(steps=listOf(step.copy(text="返回"))))
        }
    }

    @Test fun retriesArePerScriptAndCannotReplayUnconfirmedRequests() {
        val counts = PopupBudget()
        assertEquals(1,counts.take(notice,false))
        assertThrows(IllegalStateException::class.java) { counts.take(notice,false) }
        assertThrows(IllegalStateException::class.java) { counts.take(network,true) }
        for (i in 1..3) assertEquals(i,counts.take(network,false))
        assertThrows(IllegalStateException::class.java) { counts.take(network,false) }
        counts.reset()
        assertEquals(1,counts.take(network,false))
        assertThrows(IllegalStateException::class.java) { counts.take(manual,false) }
    }

    @Test fun activeDownloadsPauseButPatchNotesCanBeClosed() {
        listOf("立即更新","遊戲版本過舊","是否下載資源","アップデートが必要","Mandatory update",
            "Download additional data").forEach { text ->
            assertTrue(text,Safety.screenWarning(listOf(text)))
            assertFalse(text,Safety.maintenanceOnly(listOf("维护中",text)))
        }
        assertFalse(Safety.screenWarning(listOf("更新公告","关闭")))
    }
}
